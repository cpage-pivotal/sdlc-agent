package org.tanzu.sdlc.host;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.transport.URIish;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.client.AcpHarnessClientFactory;
import org.springaicommunity.acp.harness.config.AcpHarnessSettings;
import org.springaicommunity.acp.harness.runtime.AcpHarnessLaunchSpec;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;
import org.springaicommunity.acp.harness.runtime.ToolNames;
import org.springaicommunity.acp.harness.test.ScriptedAcpAgent;
import org.tanzu.sdlc.host.agents.AgentConnector;

import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * What the host tests stand in for: the ACP agents (scripted), Keycloak (a decoder that
 * takes {@code token-<user>} as a token for {@code <user>}, from the orchestrator) and
 * GitHub (a bare repository on disk).
 */
public final class TestHosts {

	public static final String ORCHESTRATOR = "sdlc-agent";

	private TestHosts() {
	}

	/**
	 * Connects every new agent process to a scripted agent built by the given supplier,
	 * recorded in the given list.
	 */
	public static AgentConnector scripted(Supplier<ScriptedAcpAgent> agents, List<ScriptedAcpAgent> connected) {
		return (runtime, settings) -> {
			ScriptedAcpAgent agent = agents.get();
			connected.add(agent);
			return AcpHarnessClientFactory.connect(new ScriptedRuntime(runtime.id()), settings, agent.transport());
		};
	}

	public static List<ScriptedAcpAgent> recorder() {
		return new CopyOnWriteArrayList<>();
	}

	/**
	 * A decoder taking {@code token-<user>} for a token of that user obtained by the
	 * orchestrator, and {@code other-<user>} for one obtained by another client.
	 */
	public static JwtDecoder jwtDecoder() {
		return token -> {
			String user;
			String client;
			if (token.startsWith("token-")) {
				user = token.substring("token-".length());
				client = ORCHESTRATOR;
			}
			else if (token.startsWith("other-")) {
				user = token.substring("other-".length());
				client = "someone-else";
			}
			else {
				throw new BadJwtException("Not a test token");
			}
			if (!ORCHESTRATOR.equals(client)) {
				throw new BadJwtException("The token was not issued to the orchestrator");
			}
			Instant now = Instant.now();
			return Jwt.withTokenValue(token)
				.header("alg", "none")
				.subject(user)
				.claim("azp", client)
				.claim("name", capitalized(user))
				.claim("email", user + "@example.com")
				.issuedAt(now)
				.expiresAt(now.plusSeconds(3600))
				.build();
		};
	}

	/**
	 * A bare repository standing in for GitHub, with one commit on {@code main}.
	 * @return its clone URL
	 */
	public static String origin(Path directory) {
		try {
			Path bare = directory.resolve("origin.git");
			Git.init().setBare(true).setInitialBranch("main").setDirectory(bare.toFile()).call().close();
			Path seed = Files.createDirectories(directory.resolve("seed"));
			try (Git git = Git.init().setInitialBranch("main").setDirectory(seed.toFile()).call()) {
				Files.writeString(seed.resolve("README.md"), "# Shop\n");
				Files.writeString(seed.resolve("App.java"), "class App {}\n");
				git.add().addFilepattern(".").call();
				PersonIdent maintainer = new PersonIdent("Maintainer", "maintainer@example.com");
				git.commit()
					.setMessage("Initial commit")
					.setAuthor(maintainer)
					.setCommitter(maintainer)
					.setSign(false)
					.call();
				git.remoteAdd().setName("origin").setUri(new URIish(bare.toUri().toString())).call();
				git.push().setRemote("origin").add("main").call();
			}
			return bare.toUri().toString();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		catch (GitAPIException | URISyntaxException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static String capitalized(String user) {
		return user.isEmpty() ? user : Character.toUpperCase(user.charAt(0)) + user.substring(1);
	}

	/**
	 * A runtime whose agent is already running, under the real runtime's id.
	 */
	record ScriptedRuntime(String id) implements AcpHarnessRuntime {

		@Override
		public AcpHarnessLaunchSpec launch(AcpHarnessSettings settings) {
			throw new UnsupportedOperationException("The scripted agent is already running");
		}

		@Override
		public @Nullable String toolNameOf(AcpSchema.@Nullable ToolCallUpdate toolCall) {
			return ToolNames.fromRawInput(toolCall);
		}

	}

}
