package org.tanzu.agent.a2a.client;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.a2aproject.sdk.client.ClientBuilder;
import org.a2aproject.sdk.client.transport.jsonrpc.JSONRPCTransport;
import org.a2aproject.sdk.client.transport.jsonrpc.JSONRPCTransportConfigBuilder;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallInterceptor;
import org.a2aproject.sdk.client.transport.spi.interceptors.PayloadAndHeaders;
import org.a2aproject.sdk.spec.AgentCard;
import org.jspecify.annotations.Nullable;

import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * Sends a user's access token as the bearer of every A2A call: sending a message,
 * streamed or not, reading and cancelling a task.
 *
 * <p>
 * The interceptor is bound to one user's token supplier, and a remote agent node is built
 * per run with the run owner's tokens. The supplier is asked on every call, so it can
 * refresh an expiring token.
 *
 * <p>
 * Spring AI Agent 0.8.1 added {@code callContext(..)}, a per-call
 * {@code ClientCallContext}, but {@code A2ANativeRemoteAgent} still cancels a task without
 * it: a bearer sent that way would be missing from {@code tasks/cancel}, and cancelling a
 * run would leave the remote task running. Until it is passed there too, the interceptor
 * stays.
 *
 * <pre class="code">
 * A2ARemoteAgent.builder(card)
 *     .inputType(Plan.class)
 *     .outputConverter(ChangeSummary.class, DataPartOutput.of(ChangeSummary.class))
 *     .configureClient(BearerForwarding.of(() -&gt; userTokens.accessToken(owner)))
 *     .build();
 * </pre>
 */
public final class BearerForwarding extends ClientCallInterceptor {

	private final Supplier<String> token;

	private BearerForwarding(Supplier<String> token) {
		this.token = token;
	}

	/**
	 * A customizer of the remote agent's A2A clients, whose JSON-RPC transport sends the
	 * supplied token as the bearer of every call.
	 */
	public static Consumer<ClientBuilder> of(Supplier<String> token) {
		Assert.notNull(token, "token must not be null");
		return builder -> builder.withTransport(JSONRPCTransport.class,
				new JSONRPCTransportConfigBuilder().addInterceptor(new BearerForwarding(token)));
	}

	@Override
	public PayloadAndHeaders intercept(String methodName, @Nullable Object payload, Map<String, String> headers,
			@Nullable AgentCard agentCard, @Nullable ClientCallContext clientCallContext) {
		String value = this.token.get();
		Assert.state(StringUtils.hasText(value), "No access token to call the remote agent with");
		Map<String, String> withBearer = new HashMap<>(headers);
		withBearer.put("Authorization", "Bearer " + value);
		return new PayloadAndHeaders(payload, withBearer);
	}

}
