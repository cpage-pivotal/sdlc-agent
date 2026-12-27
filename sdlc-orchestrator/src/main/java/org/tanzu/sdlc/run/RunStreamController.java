package org.tanzu.sdlc.run;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.identity.SignedInUser;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * A run's events as Server-Sent Events: its log from where the client is (its
 * {@code Last-Event-ID}, or {@code ?after=}), then each event as it happens. Each event's
 * id is its place in the log and its data is {@code {seq, type, at, data}}; a comment
 * keeps the connection open while the run is quiet. What isn't in the log (the run's
 * questions) comes as named events without an id.
 *
 * <p>
 * The stream stays open while the run can still go on (a run waiting for approval, or
 * one that failed, may be resumed or retried) and ends once the run can't. A client that
 * goes away only stops its own stream, never the run. A client that can't keep up is
 * dropped, and replays what it missed when it reconnects.
 */
@RestController
class RunStreamController {

	private static final Log logger = LogFactory.getLog(RunStreamController.class);

	private final Runs runs;

	private final RunEvents events;

	private final RunProperties properties;

	RunStreamController(Runs runs, RunEvents events, RunProperties properties) {
		this.runs = runs;
		this.events = events;
		this.properties = properties;
	}

	@GetMapping(path = "/api/runs/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	SseEmitter events(@PathVariable String id, @RequestHeader(name = "Last-Event-ID", required = false) @Nullable Long lastEventId,
			@RequestParam(required = false) @Nullable Long after, Authentication authentication,
			HttpServletResponse response) {
		SignedInUser user = SignedInUser.of(authentication);
		this.runs.get(user, id);
		// Proxies (nginx, the gorouter's peers) must not hold the events back
		response.setHeader("X-Accel-Buffering", "no");
		response.setHeader("Cache-Control", "no-cache");

		SseEmitter emitter = new SseEmitter();
		Stream stream = new Stream(id, emitter, this.properties.keepAlive(), this.properties.streamBuffer());
		long from = (lastEventId != null) ? lastEventId : (after != null) ? after : 0;
		stream.subscription = this.events.subscribe(id, from, stream);
		// A run that can't go on any more has its whole log replayed: end after it
		if (this.runs.get(user, id).status().isFinal()) {
			stream.end();
		}
		emitter.onCompletion(stream::stop);
		emitter.onTimeout(stream::stop);
		emitter.onError(error -> stream.stop());
		stream.writer = Thread.ofVirtual().name("run-stream-" + id).start(stream::write);
		return emitter;
	}

	/**
	 * One client's stream of a run: the events wait in a queue of their own, which a
	 * virtual thread writes out, so that a slow client never holds up the run.
	 */
	private static final class Stream implements RunEvents.Subscriber {

		private static final Object END = new Object();

		private final String runId;

		private final SseEmitter emitter;

		private final Duration keepAlive;

		private final BlockingQueue<Object> queue;

		private volatile boolean closing;

		private volatile boolean stopped;

		volatile RunEvents.@Nullable Subscription subscription;

		volatile @Nullable Thread writer;

		Stream(String runId, SseEmitter emitter, Duration keepAlive, int capacity) {
			this.runId = runId;
			this.emitter = emitter;
			this.keepAlive = keepAlive;
			this.queue = new LinkedBlockingQueue<>(capacity);
		}

		@Override
		public void deliver(StoredEvent event) {
			if (!this.closing && !this.queue.offer(event)) {
				// Too far behind: send what is queued, then end, and the client replays the rest
				logger.debug("A client of run " + this.runId + " fell behind; its stream ends");
				end();
			}
		}

		@Override
		public void announce(RunEvents.Announcement announcement) {
			// One that is lost to a full queue is read again when the client reconnects
			if (!this.closing && !this.queue.offer(announcement)) {
				end();
			}
		}

		@Override
		public void end() {
			this.closing = true;
			this.queue.offer(END);
		}

		void write() {
			try {
				while (!this.stopped) {
					Object item = this.queue.poll(this.keepAlive.toMillis(), TimeUnit.MILLISECONDS);
					if (item == null) {
						if (this.closing) {
							break;
						}
						this.emitter.send(SseEmitter.event().comment("keep-alive"));
					}
					else if (item == END) {
						break;
					}
					else if (item instanceof RunEvents.Announcement announcement) {
						// Without an id, so the client's place in the log stays where it is
						this.emitter.send(SseEmitter.event()
							.name(announcement.name())
							.data(announcement.data(), MediaType.APPLICATION_JSON));
					}
					else {
						StoredEvent event = (StoredEvent) item;
						this.emitter.send(SseEmitter.event().id(Long.toString(event.seq())).data(event.envelope()));
					}
					if (this.closing && this.queue.isEmpty()) {
						break;
					}
				}
				complete();
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			catch (IOException | IllegalStateException ex) {
				// The client went away; the run goes on
				logger.debug("A client of run " + this.runId + " went away: " + ex.getMessage());
			}
			finally {
				unsubscribe();
			}
		}

		void stop() {
			this.stopped = true;
			unsubscribe();
			Thread writer = this.writer;
			if (writer != null && writer != Thread.currentThread()) {
				writer.interrupt();
			}
		}

		private void complete() {
			try {
				this.emitter.complete();
			}
			catch (IllegalStateException ex) {
				// completed already
			}
		}

		private void unsubscribe() {
			RunEvents.Subscription subscription = this.subscription;
			if (subscription != null) {
				subscription.close();
			}
		}

	}

}
