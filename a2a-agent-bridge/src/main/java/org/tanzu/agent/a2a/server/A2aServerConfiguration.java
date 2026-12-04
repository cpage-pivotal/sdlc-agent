package org.tanzu.agent.a2a.server;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.server.events.InMemoryQueueManager;
import org.a2aproject.sdk.server.events.MainEventBus;
import org.a2aproject.sdk.server.events.MainEventBusProcessor;
import org.a2aproject.sdk.server.requesthandlers.DefaultRequestHandler;
import org.a2aproject.sdk.server.tasks.InMemoryPushNotificationConfigStore;
import org.a2aproject.sdk.server.tasks.InMemoryTaskStore;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.transport.jsonrpc.handler.JSONRPCHandler;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.util.ReflectionUtils;

/**
 * The A2A server of an application that declares an agent: an {@link AgentExecutor}
 * bean (typically a {@link ProgressForwardingExecutor}) and its {@link AgentCard}. It
 * wires the SDK's request handler, task store, queues and event bus, which the SDK
 * otherwise gets from CDI, and serves them with {@link A2aJsonRpcController}.
 *
 * <p>
 * Tasks are kept in memory, owned by the caller who created them ({@link TaskOwnership}),
 * without their progress history and only for {@code a2a.server.task-retention} after
 * they end ({@link BoundedTaskStore}). Push notifications are not offered.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnBean({ AgentExecutor.class, AgentCard.class })
@EnableConfigurationProperties(A2aServerProperties.class)
public class A2aServerConfiguration {

	private static final Duration CONSUMPTION_TIMEOUT = Duration.ofSeconds(5);

	@Bean
	TaskOwnership a2aTaskOwnership() {
		return new TaskOwnership();
	}

	@Bean
	BoundedTaskStore a2aTaskStore(TaskOwnership ownership, A2aServerProperties properties) {
		return new BoundedTaskStore(new InMemoryTaskStore(ownership), properties.taskRetention(), Clock.systemUTC(),
				ownership::forget);
	}

	/**
	 * The SDK's server objects. They are kept out of the application context: Spring
	 * would honour their CDI annotations ({@code @Inject} fields, {@code @PostConstruct}),
	 * re-injecting what the builder set.
	 */
	@Bean
	A2aServer a2aServer(AgentExecutor agentExecutor, AgentCard card, BoundedTaskStore taskStore,
			TaskOwnership ownership, A2aServerProperties properties) {
		MainEventBus eventBus = new MainEventBus();
		InMemoryQueueManager queueManager = new InMemoryQueueManager(taskStore, eventBus);
		MainEventBusProcessor processor = new MainEventBusProcessor(eventBus, taskStore, (event, task) -> {
		}, queueManager);
		// One thread per running agent (and per stream being written), one per consumer of
		// a task's events
		ExecutorService agents = Executors.newCachedThreadPool(daemon("a2a-agent-"));
		ExecutorService eventConsumers = Executors.newCachedThreadPool(daemon("a2a-event-consumer-"));
		DefaultRequestHandler requestHandler = DefaultRequestHandler.builder()
			.agentExecutor(agentExecutor)
			.taskStore(taskStore)
			.queueManager(queueManager)
			.pushConfigStore(new InMemoryPushNotificationConfigStore())
			.pushNotificationsEnabled(false)
			.mainEventBusProcessor(processor)
			.executor(agents)
			.eventConsumerExecutor(eventConsumers)
			.authorizationProvider(ownership)
			.build();
		setBlockingTimeout(requestHandler, properties.blockingTimeout());
		return new A2aServer(new JSONRPCHandler(card, requestHandler, agents), requestHandler, processor, agents,
				eventConsumers);
	}

	@Bean
	A2aJsonRpcController a2aJsonRpcController(A2aServer server, AgentCard card, A2aServerProperties properties) {
		return new A2aJsonRpcController(server.handler(), card, properties.streamTimeout());
	}

	/**
	 * The builder sets the waits of a blocking {@code SendMessage} for tests (5 seconds for
	 * the agent, 2 for the SDK's consumer of its events) and offers no setter; the CDI
	 * path reads them from configuration. The consumer alone may take 1.5 seconds to
	 * close after the agent ends, so the production default of 5 seconds is restored.
	 */
	static void setBlockingTimeout(DefaultRequestHandler handler, Duration agentTimeout) {
		setSeconds(handler, "agentCompletionTimeoutSeconds", agentTimeout);
		setSeconds(handler, "consumptionCompletionTimeoutSeconds", CONSUMPTION_TIMEOUT);
	}

	private static void setSeconds(DefaultRequestHandler handler, String name, Duration value) {
		ReflectionUtils.setField(field(name), handler, Math.toIntExact(value.toSeconds()));
	}

	private static Field field(String name) {
		Field field = ReflectionUtils.findField(DefaultRequestHandler.class, name, int.class);
		if (field == null) {
			throw new IllegalStateException("DefaultRequestHandler." + name + " is gone: "
					+ "check how this a2a-java version bounds a blocking SendMessage");
		}
		ReflectionUtils.makeAccessible(field);
		return field;
	}

	private static ThreadFactory daemon(String prefix) {
		AtomicInteger count = new AtomicInteger();
		return runnable -> {
			Thread thread = new Thread(runnable, prefix + count.incrementAndGet());
			thread.setDaemon(true);
			return thread;
		};
	}

	/**
	 * The SDK's server: its JSON-RPC handler, the request handler behind it, the event
	 * bus processor and the threads, stopped with the context.
	 */
	record A2aServer(JSONRPCHandler handler, DefaultRequestHandler requestHandler, MainEventBusProcessor processor,
			ExecutorService agents, ExecutorService eventConsumers) implements DisposableBean {

		@Override
		public void destroy() {
			// stop() is the processor's @PreDestroy, not public
			Method stop = ReflectionUtils.findMethod(MainEventBusProcessor.class, "stop");
			if (stop != null) {
				ReflectionUtils.makeAccessible(stop);
				ReflectionUtils.invokeMethod(stop, this.processor);
			}
			this.agents.shutdownNow();
			this.eventConsumers.shutdownNow();
		}

	}

}
