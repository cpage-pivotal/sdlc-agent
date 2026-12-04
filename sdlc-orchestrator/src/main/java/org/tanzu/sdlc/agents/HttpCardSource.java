package org.tanzu.sdlc.agents;

import java.net.URI;

import org.a2aproject.sdk.grpc.utils.JSONRPCUtils;
import org.a2aproject.sdk.grpc.utils.ProtoUtils;
import org.a2aproject.sdk.jsonrpc.common.json.JsonProcessingException;
import org.a2aproject.sdk.spec.AgentCard;

import org.springframework.web.client.RestClient;

/**
 * Reads agent cards over HTTP, as the A2A SDK's card resolver does, but with this
 * application's client and its timeouts: the card's request is how a run finds out
 * whether a host is up.
 */
class HttpCardSource implements CardSource {

	private final RestClient client;

	HttpCardSource(RestClient client) {
		this.client = client;
	}

	@Override
	public AgentCard card(URI baseUrl) {
		String json = this.client.get()
			.uri(RemoteRoles.resolve(baseUrl, AGENT_CARD_PATH))
			.retrieve()
			.body(String.class);
		if (json == null) {
			throw new IllegalStateException("The agent card at " + baseUrl + " is empty");
		}
		return parse(json);
	}

	static AgentCard parse(String json) {
		try {
			org.a2aproject.sdk.grpc.AgentCard.Builder card = org.a2aproject.sdk.grpc.AgentCard.newBuilder();
			JSONRPCUtils.parseJsonString(json, card, "", true);
			return ProtoUtils.FromProto.agentCard(card);
		}
		catch (JsonProcessingException ex) {
			throw new IllegalStateException("Not an agent card: " + ex.getMessage(), ex);
		}
	}

}
