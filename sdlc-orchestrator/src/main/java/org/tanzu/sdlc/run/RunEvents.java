package org.tanzu.sdlc.run;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.run.RunActivity.Text;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each run's event log, and who is listening to it: what is published is stored in order
 * ({@link RunRepository}), then handed to the run's subscribers.
 *
 * <p>
 * Text arrives in small pieces (a host's flush, a model's token), so consecutive pieces
 * of one actor are merged, and written once they stop coming for
 * {@code sdlc.runs.text-flush} or anything else is published. A subscriber gets the log
 * from where it says it is, then what follows, without a gap or a repeat: replay and
 * publication take the run's lock.
 *
 * <p>
 * The sequence of a run's log is kept here, which assumes one orchestrator instance.
 */
public class RunEvents implements AutoCloseable {

	private static final Log logger = LogFactory.getLog(RunEvents.class);

	/** How long a run's channel stays without subscribers or anything published. */
	private static final Duration IDLE = Duration.ofMinutes(10);

	private final RunRepository repository;

	private final JsonMapper json;

	private final Clock clock;

	private final Duration textFlush;

	private final Map<String, Channel> channels = new ConcurrentHashMap<>();

	private final ScheduledExecutorService flusher;

	public RunEvents(RunRepository repository, JsonMapper json, Clock clock, Duration textFlush) {
		this.repository = repository;
		this.json = json;
		this.clock = clock;
		this.textFlush = textFlush;
		this.flusher = Executors
			.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("run-events-flush").factory());
		long period = Math.max(textFlush.toMillis() / 2, 10);
		this.flusher.scheduleWithFixedDelay(this::sweep, period, period, TimeUnit.MILLISECONDS);
	}

	/**
	 * Records what a run did, and tells its subscribers.
	 */
	public void publish(String runId, RunActivity activity) {
		Channel channel = acquire(runId);
		try {
			channel.touched = now();
			if (activity instanceof Text text) {
				Text pending = channel.pending;
				if (pending != null && pending.continuedBy(text)) {
					channel.pending = pending.append(text);
				}
				else {
					flush(channel);
					channel.pending = text;
					channel.pendingSince = channel.touched;
				}
			}
			else {
				flush(channel);
				write(channel, activity);
			}
		}
		finally {
			channel.lock.unlock();
		}
	}

	/**
	 * Hands the subscriber the run's events after {@code afterSeq}, then each new one as
	 * it is published, until the subscription is closed.
	 */
	public Subscription subscribe(String runId, long afterSeq, Subscriber subscriber) {
		Channel channel = acquire(runId);
		try {
			for (StoredEvent event : this.repository.events(runId, afterSeq)) {
				subscriber.deliver(event);
			}
			channel.subscribers.add(subscriber);
		}
		finally {
			channel.lock.unlock();
		}
		return () -> channel.subscribers.remove(subscriber);
	}

	/**
	 * Tells the run's subscribers something that is no part of its log: it isn't stored,
	 * so whoever joins later has to read it elsewhere.
	 */
	public void announce(String runId, Announcement announcement) {
		Channel channel = acquire(runId);
		try {
			channel.subscribers.forEach(subscriber -> subscriber.announce(announcement));
		}
		finally {
			channel.lock.unlock();
		}
	}

	@Override
	public void close() {
		this.flusher.shutdownNow();
		this.channels.values().forEach(channel -> {
			channel.lock.lock();
			try {
				flush(channel);
			}
			catch (RuntimeException ex) {
				logger.warn("Could not write the last text of run " + channel.runId, ex);
			}
			finally {
				channel.lock.unlock();
			}
		});
	}

	/**
	 * Writes the text that stopped coming, and forgets the channels nobody uses.
	 */
	private void sweep() {
		Instant now = now();
		for (Channel channel : this.channels.values()) {
			if (!channel.lock.tryLock()) {
				continue;
			}
			try {
				Instant since = channel.pendingSince;
				if (channel.pending != null && since != null
						&& !since.plus(this.textFlush).isAfter(now)) {
					flush(channel);
				}
				if (channel.pending == null && channel.subscribers.isEmpty()
						&& channel.touched.plus(IDLE).isBefore(now)) {
					channel.removed = true;
					this.channels.remove(channel.runId, channel);
				}
			}
			catch (RuntimeException ex) {
				logger.warn("Could not write the text of run " + channel.runId, ex);
			}
			finally {
				channel.lock.unlock();
			}
		}
	}

	/**
	 * The run's channel, locked.
	 */
	private Channel acquire(String runId) {
		while (true) {
			Channel channel = this.channels.computeIfAbsent(runId,
					id -> new Channel(id, this.repository.lastSeq(id), now()));
			channel.lock.lock();
			if (!channel.removed) {
				return channel;
			}
			channel.lock.unlock();
		}
	}

	private void flush(Channel channel) {
		Text pending = channel.pending;
		if (pending != null) {
			channel.pending = null;
			channel.pendingSince = null;
			write(channel, pending);
		}
	}

	private void write(Channel channel, RunActivity activity) {
		String payload = this.json.writeValueAsString(activity);
		StoredEvent event = this.repository.append(channel.runId, channel.seq + 1, activity.type(), payload);
		channel.seq = event.seq();
		for (Subscriber subscriber : channel.subscribers) {
			subscriber.deliver(event);
		}
		if (activity instanceof RunActivity.Status status && status.status().isFinal()) {
			channel.subscribers.forEach(Subscriber::end);
		}
	}

	private Instant now() {
		return Instant.now(this.clock);
	}

	/**
	 * Something about a run that isn't in its log.
	 *
	 * @param name what it is: the stream's event name
	 * @param data its content, written as JSON
	 */
	public record Announcement(String name, Object data) {
	}

	/**
	 * Hears a run's events. Called with the run's lock held: it must not block.
	 */
	public interface Subscriber {

		void deliver(StoredEvent event);

		/**
		 * Hears something that isn't in the log.
		 */
		default void announce(Announcement announcement) {
		}

		/**
		 * Nothing more will come: the run is over.
		 */
		void end();

	}

	/**
	 * Stops a subscriber hearing more.
	 */
	@FunctionalInterface
	public interface Subscription extends AutoCloseable {

		@Override
		void close();

	}

	private static final class Channel {

		final String runId;

		final ReentrantLock lock = new ReentrantLock();

		final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();

		long seq;

		@Nullable Text pending;

		@Nullable Instant pendingSince;

		Instant touched;

		boolean removed;

		Channel(String runId, long seq, Instant now) {
			this.runId = runId;
			this.seq = seq;
			this.touched = now;
		}

	}

}
