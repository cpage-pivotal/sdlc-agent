package org.tanzu.agent.a2a.server;

import java.io.IOException;
import java.net.URI;
import java.security.Principal;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.JsonFormat;
import jakarta.servlet.http.HttpServletRequest;
import org.a2aproject.sdk.common.A2AHeaders;
import org.a2aproject.sdk.grpc.utils.JSONRPCUtils;
import org.a2aproject.sdk.grpc.utils.ProtoUtils;
import org.a2aproject.sdk.jsonrpc.common.json.IdJsonMappingException;
import org.a2aproject.sdk.jsonrpc.common.json.InvalidParamsJsonMappingException;
import org.a2aproject.sdk.jsonrpc.common.json.JsonMappingException;
import org.a2aproject.sdk.jsonrpc.common.json.JsonProcessingException;
import org.a2aproject.sdk.jsonrpc.common.json.MethodNotFoundJsonMappingException;
import org.a2aproject.sdk.jsonrpc.common.wrappers.A2ARequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.A2AResponse;
import org.a2aproject.sdk.jsonrpc.common.wrappers.CancelTaskRequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.CreateTaskPushNotificationConfigRequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.DeleteTaskPushNotificationConfigRequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.GetExtendedAgentCardRequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.GetTaskPushNotificationConfigRequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.GetTaskRequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.ListTaskPushNotificationConfigsRequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.ListTasksRequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.SendMessageRequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.SendStreamingMessageRequest;
import org.a2aproject.sdk.jsonrpc.common.wrappers.SendStreamingMessageResponse;
import org.a2aproject.sdk.jsonrpc.common.wrappers.SubscribeToTaskRequest;
import org.a2aproject.sdk.server.ServerCallContext;
import org.a2aproject.sdk.server.auth.UnauthenticatedUser;
import org.a2aproject.sdk.server.auth.User;
import org.a2aproject.sdk.server.util.sse.SseFormatter;
import org.a2aproject.sdk.spec.A2AError;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.InternalError;
import org.a2aproject.sdk.spec.InvalidParamsError;
import org.a2aproject.sdk.spec.InvalidRequestError;
import org.a2aproject.sdk.spec.JSONParseError;
import org.a2aproject.sdk.spec.MethodNotFoundError;
import org.a2aproject.sdk.transport.jsonrpc.context.JSONRPCContextKeys;
import org.a2aproject.sdk.transport.jsonrpc.handler.JSONRPCHandler;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * The A2A JSON-RPC binding (A2A v1.0) on Spring MVC, in front of the SDK's
 * {@link JSONRPCHandler}:
 * <ul>
 * <li>{@code POST} on the endpoint path ({@code a2a.server.path}, {@code /a2a} by
 * default) takes every method. {@code SendStreamingMessage} and {@code SubscribeToTask}
 * answer with server-sent events, one JSON-RPC response per event; the others with one
 * JSON-RPC response.</li>
 * <li>{@code GET /.well-known/agent-card.json} serves the agent card. A relative
 * interface URL in the card (e.g. {@code /a2a}) is resolved against the request, so the
 * card names the address the caller reached the host at.</li>
 * </ul>
 * The SDK is handed the caller the servlet request carries (for Spring Security, its
 * {@code Authentication}), which the executor records in {@link A2aCallers} and the task
 * store uses for ownership.
 */
@RestController
public class A2aJsonRpcController {

	private static final Log logger = LogFactory.getLog(A2aJsonRpcController.class);

	/** The path of the agent card, per the A2A specification. */
	public static final String AGENT_CARD_PATH = "/.well-known/agent-card.json";

	private final JSONRPCHandler handler;

	private final AgentCard card;

	private final Duration streamTimeout;

	public A2aJsonRpcController(JSONRPCHandler handler, AgentCard card, Duration streamTimeout) {
		this.handler = handler;
		this.card = card;
		this.streamTimeout = streamTimeout;
	}

	@GetMapping(path = AGENT_CARD_PATH, produces = MediaType.APPLICATION_JSON_VALUE)
	public String agentCard() throws InvalidProtocolBufferException {
		URI base = ServletUriComponentsBuilder.fromCurrentContextPath().build().toUri();
		List<AgentInterface> interfaces = this.card.supportedInterfaces()
			.stream()
			.map(i -> new AgentInterface(i.protocolBinding(), base.resolve(i.url()).toString(), i.tenant(),
					i.protocolVersion()))
			.toList();
		AgentCard resolved = AgentCard.builder(this.card).supportedInterfaces(interfaces).build();
		return JsonFormat.printer().print(ProtoUtils.ToProto.agentCard(resolved));
	}

	@PostMapping(path = "${a2a.server.path:/a2a}", consumes = MediaType.APPLICATION_JSON_VALUE)
	public Object handle(@RequestBody String body, HttpServletRequest request) {
		A2ARequest<?> parsed;
		try {
			parsed = JSONRPCUtils.parseRequestBody(body, null);
		}
		catch (JsonProcessingException ex) {
			return json(JSONRPCUtils.toJsonRPCErrorResponse(idOf(ex), errorOf(ex)));
		}
		catch (RuntimeException ex) {
			// gson's own syntax errors are not wrapped
			return json(JSONRPCUtils.toJsonRPCErrorResponse(null, new JSONParseError(ex.getMessage())));
		}
		ServerCallContext context = callContext(request, parsed.getMethod());
		try {
			if (parsed instanceof SendStreamingMessageRequest streaming) {
				return stream(this.handler.onMessageSendStream(streaming, context), context);
			}
			if (parsed instanceof SubscribeToTaskRequest subscribe) {
				return stream(this.handler.onSubscribeToTask(subscribe, context), context);
			}
			return json(serialize(dispatch(parsed, context)));
		}
		catch (A2AError ex) {
			return json(JSONRPCUtils.toJsonRPCErrorResponse(parsed.getId(), ex));
		}
	}

	private A2AResponse<?> dispatch(A2ARequest<?> request, ServerCallContext context) {
		return switch (request) {
			case SendMessageRequest r -> this.handler.onMessageSend(r, context);
			case GetTaskRequest r -> this.handler.onGetTask(r, context);
			case CancelTaskRequest r -> this.handler.onCancelTask(r, context);
			case ListTasksRequest r -> this.handler.onListTasks(r, context);
			case CreateTaskPushNotificationConfigRequest r -> this.handler.setPushNotificationConfig(r, context);
			case GetTaskPushNotificationConfigRequest r -> this.handler.getPushNotificationConfig(r, context);
			case ListTaskPushNotificationConfigsRequest r -> this.handler.listPushNotificationConfigs(r, context);
			case DeleteTaskPushNotificationConfigRequest r -> this.handler.deletePushNotificationConfig(r, context);
			case GetExtendedAgentCardRequest r -> this.handler.onGetExtendedCardRequest(r, context);
			default -> throw new MethodNotFoundError();
		};
	}

	private ResponseEntity<SseEmitter> stream(Flow.Publisher<SendStreamingMessageResponse> responses,
			ServerCallContext context) {
		SseEmitter emitter = new SseEmitter(this.streamTimeout.toMillis());
		responses.subscribe(new SseSubscriber(emitter, context));
		// Every event is flushed as it is written; proxies must not hold them back
		return ResponseEntity.ok()
			.header(HttpHeaders.CACHE_CONTROL, "no-cache")
			.header("X-Accel-Buffering", "no")
			.body(emitter);
	}

	private ServerCallContext callContext(HttpServletRequest request, String method) {
		Principal principal = request.getUserPrincipal();
		User user = (principal != null) ? new PrincipalUser(principal) : UnauthenticatedUser.INSTANCE;

		Map<String, String> headers = new HashMap<>();
		for (String name : Collections.list(request.getHeaderNames())) {
			// The caller's credentials stay with the servlet request: the user carries the
			// principal they authenticated
			if (!HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name)) {
				headers.put(name.toLowerCase(Locale.ROOT), request.getHeader(name));
			}
		}
		Map<String, Object> state = new HashMap<>();
		state.put(JSONRPCContextKeys.HEADERS_KEY, headers);
		state.put(JSONRPCContextKeys.METHOD_NAME_KEY, method);

		String extensions = request.getHeader(A2AHeaders.A2A_EXTENSIONS);
		Set<String> requestedExtensions = (extensions != null) ? Arrays.stream(extensions.split(","))
			.map(String::trim)
			.filter(s -> !s.isEmpty())
			.collect(Collectors.toSet()) : Set.of();
		return new ServerCallContext(user, state, requestedExtensions, request.getHeader(A2AHeaders.A2A_VERSION));
	}

	private static String serialize(A2AResponse<?> response) {
		String event = SseFormatter.formatResponseAsSSE(response, 0);
		// "data: <json>\nid: 0\n\n": the formatter is the SDK's only public serializer of
		// every response type
		return event.substring("data: ".length(), event.lastIndexOf("\nid: "));
	}

	private static ResponseEntity<String> json(String body) {
		return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body);
	}

	private static @Nullable Object idOf(JsonProcessingException ex) {
		return (ex instanceof IdJsonMappingException idEx) ? idEx.getId() : null;
	}

	private static A2AError errorOf(JsonProcessingException ex) {
		return switch (ex) {
			case MethodNotFoundJsonMappingException e -> new MethodNotFoundError();
			case InvalidParamsJsonMappingException e -> new InvalidParamsError(e.getMessage());
			case JsonMappingException e -> new InvalidRequestError(e.getMessage());
			default -> new JSONParseError(ex.getMessage());
		};
	}

	/**
	 * Writes the SDK's responses as server-sent events, one at a time. When the client
	 * goes away the subscription is cancelled; the task goes on and can be read or
	 * subscribed to again.
	 */
	private static final class SseSubscriber implements Flow.Subscriber<SendStreamingMessageResponse> {

		private final SseEmitter emitter;

		private final ServerCallContext context;

		private final AtomicLong eventId = new AtomicLong();

		private volatile Flow.@Nullable Subscription subscription;

		SseSubscriber(SseEmitter emitter, ServerCallContext context) {
			this.emitter = emitter;
			this.context = context;
		}

		@Override
		public void onSubscribe(Flow.Subscription subscription) {
			this.subscription = subscription;
			Runnable disconnect = () -> {
				subscription.cancel();
				this.context.invokeEventConsumerCancelCallback();
			};
			this.emitter.onTimeout(disconnect);
			this.emitter.onError(t -> disconnect.run());
			subscription.request(1);
		}

		@Override
		public void onNext(SendStreamingMessageResponse response) {
			if (send(response)) {
				requestNext();
			}
		}

		@Override
		public void onError(Throwable failure) {
			A2AError error = (failure instanceof A2AError a2a) ? a2a : new InternalError("Internal error");
			if (!(failure instanceof A2AError)) {
				logger.warn("A2A stream failed", failure);
			}
			if (send(new SendStreamingMessageResponse(null, error))) {
				this.emitter.complete();
			}
		}

		@Override
		public void onComplete() {
			this.emitter.complete();
		}

		private boolean send(SendStreamingMessageResponse response) {
			try {
				this.emitter.send(SseEmitter.event()
					.id(Long.toString(this.eventId.getAndIncrement()))
					.data(serialize(response), MediaType.TEXT_PLAIN));
				return true;
			}
			catch (IOException | IllegalStateException ex) {
				// The client went away, or the emitter timed out
				Flow.Subscription current = this.subscription;
				if (current != null) {
					current.cancel();
				}
				this.context.invokeEventConsumerCancelCallback();
				this.emitter.completeWithError(ex);
				return false;
			}
		}

		private void requestNext() {
			Flow.Subscription current = this.subscription;
			if (current != null) {
				current.request(1);
			}
		}

	}

}
