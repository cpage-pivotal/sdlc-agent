package org.tanzu.sdlc.host.agents;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * An agent's instructions, from {@code agents/<name>.md} on the classpath: sent on the
 * first turn of each of its ACP sessions.
 */
public final class AgentInstructions {

	private static final Map<String, String> cache = new ConcurrentHashMap<>();

	private AgentInstructions() {
	}

	public static String load(String agentName) {
		return cache.computeIfAbsent(agentName, AgentInstructions::read);
	}

	private static String read(String agentName) {
		String path = "agents/" + agentName + ".md";
		try (InputStream in = AgentInstructions.class.getClassLoader().getResourceAsStream(path)) {
			if (in == null) {
				throw new IllegalStateException("No instructions at classpath:" + path);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

}
