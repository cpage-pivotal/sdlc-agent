package org.tanzu.agent.a2a.server;

import org.a2aproject.sdk.server.TransportMetadata;

/**
 * Tells the SDK this application serves the JSON-RPC transport. The SDK checks an agent
 * card's interfaces against the transports found with a {@code ServiceLoader}, which only
 * its own server integrations register.
 */
public final class JsonRpcTransportMetadata implements TransportMetadata {

	@Override
	public String getTransportProtocol() {
		return "JSONRPC";
	}

}
