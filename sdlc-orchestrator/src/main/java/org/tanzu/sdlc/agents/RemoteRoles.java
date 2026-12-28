package org.tanzu.sdlc.agents;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentExtension;
import org.a2aproject.sdk.spec.AgentInterface;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.client.BearerForwarding;
import org.tanzu.agent.a2a.client.DataPartOutput;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.DeployRequest;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.HostPaths;
import org.tanzu.sdlc.contract.ImplementRequest;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.ReviewRequest;
import org.tanzu.sdlc.contract.Role;
import org.tanzu.sdlc.identity.UserTokens;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.a2a.client.A2ARemoteAgent;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The agent hosts as Spring AI Agent's {@code A2ARemoteAgent}s, built for each run with
 * the bridge's client pieces: the run owner's token as every call's bearer
 * ({@code BearerForwarding}), the host's typed answer ({@code DataPartOutput}), and the
 * host's own timeout.
 *
 * <p>
 * A run is pinned to one instance of each host, the one that holds its sessions and its
 * workspace. The instance follows from the run's id, so the choice needs no storage and
 * survives a restart of the orchestrator; a host that is scaled while runs are open moves
 * some of them, which then start new sessions from the plan and the latest feedback (the
 * branch is pushed after every turn).
 *
 * <p>
 * The host's agent card is read before every call. That is a cheap liveness check, which
 * fails the stage as {@value #HOST_UNAVAILABLE} before the call is made. The card says
 * which path the host serves A2A at; the host and port are always the configured
 * ones, so the user's token goes nowhere else. The card also says what the host's agents
 * run with ({@link AgentProfile}), which the run records.
 */
public class RemoteRoles implements RunAgents.Factory {

	/** The failure code of a stage whose host can't be reached. */
	public static final String HOST_UNAVAILABLE = "host_unavailable";

	private static final Log logger = LogFactory.getLog(RemoteRoles.class);

	private static final String JSONRPC = "JSONRPC";

	private static final JsonMapper PARAMS = new JsonMapper();

	private final HostsProperties hosts;

	private final UserTokens tokens;

	private final CardSource cards;

	private final RestClient client;

	private final RestClient questions;

	/**
	 * @param client releases runs and stops questions
	 * @param questions asks questions, and waits as long as an answer may take
	 */
	public RemoteRoles(HostsProperties hosts, UserTokens tokens, CardSource cards, RestClient client,
			RestClient questions) {
		this.hosts = hosts;
		this.tokens = tokens;
		this.cards = cards;
		this.client = client;
		this.questions = questions;
	}

	@Override
	public RunAgents forRun(String runId, String ownerId) {
		return new RemoteRunAgents(runId, ownerId);
	}

	/**
	 * Which instance of the host a run is pinned to.
	 */
	public int instance(Role role, String runId) {
		int instances = this.hosts.host(role).instances();
		return (instances > 1) ? Math.floorMod(runId.hashCode(), instances) : 0;
	}

	/**
	 * The base URL a run reaches the host at: its pinned instance's, when it has more than
	 * one.
	 */
	public URI baseUrl(Role role, String runId) {
		HostsProperties.Host host = this.hosts.host(role);
		if (host.instances() == 1) {
			return host.url();
		}
		return UriComponentsBuilder.fromUri(host.url())
			.host(instance(role, runId) + "." + host.url().getHost())
			.build(true)
			.toUri();
	}

	/**
	 * An agent calling the role's host, as its card describes it, for one call of the run.
	 */
	private <I, O> Agent<I, O> agent(Role role, String runId, String ownerId, Class<I> input, Class<O> output,
			AgentCard card) {
		return A2ARemoteAgent.builder(card)
			.inputType(input)
			.outputConverter(output, DataPartOutput.of(output))
			.configureClient(BearerForwarding.of(this.tokens.bearer(ownerId)))
			.timeout(this.hosts.host(role).timeout())
			.build();
	}

	/**
	 * The host's card, with its A2A interface at the configured address.
	 */
	AgentCard card(Role role, URI base) {
		AgentCard card;
		try {
			card = this.cards.card(base);
		}
		catch (RuntimeException ex) {
			throw new TaskFailedException(HOST_UNAVAILABLE,
					role.appName() + " is not answering at " + base + " (" + ex.getMessage() + ")");
		}
		AgentInterface jsonRpc = card.supportedInterfaces()
			.stream()
			.filter(i -> JSONRPC.equalsIgnoreCase(i.protocolBinding()))
			.findFirst()
			.orElseThrow(() -> new TaskFailedException(HOST_UNAVAILABLE,
					role.appName() + " at " + base + " serves no JSON-RPC A2A interface"));
		String path = URI.create(jsonRpc.url()).getRawPath();
		AgentInterface pinned = new AgentInterface(JSONRPC, resolve(base, (path != null) ? path : "/").toString(),
				jsonRpc.tenant());
		return AgentCard.builder(card).supportedInterfaces(List.of(pinned)).build();
	}

	/**
	 * What the card says the host's agents run with, if it says.
	 */
	static @Nullable AgentProfile profile(AgentCard card) {
		List<AgentExtension> extensions = (card.capabilities() != null) ? card.capabilities().extensions() : null;
		if (extensions == null) {
			return null;
		}
		return extensions.stream()
			.filter(extension -> AgentProfile.EXTENSION_URI.equals(extension.uri()) && extension.params() != null)
			.findFirst()
			.map(extension -> {
				try {
					return PARAMS.convertValue(extension.params(), AgentProfile.class);
				}
				catch (RuntimeException ex) {
					logger.warn(card.name() + " describes its agents in a way this orchestrator can't read: "
							+ ex.getMessage());
					return null;
				}
			})
			.orElse(null);
	}

	/**
	 * Releases the run on every host, as its owner.
	 */
	boolean release(String runId, String ownerId, @Nullable String repoName) {
		String token;
		try {
			token = this.tokens.accessToken(ownerId);
		}
		catch (RuntimeException ex) {
			logger.warn("Can't release run " + runId + " on the hosts without its owner's token: " + ex.getMessage());
			return false;
		}
		boolean released = true;
		for (Role role : Role.values()) {
			URI uri = UriComponentsBuilder.fromUri(baseUrl(role, runId))
				.path(HostPaths.RUN)
				.queryParamIfPresent("repo", Optional.ofNullable(repoName))
				.buildAndExpand(runId)
				.encode()
				.toUri();
			try {
				this.client.delete().uri(uri).headers(h -> h.setBearerAuth(token)).retrieve().toBodilessEntity();
			}
			catch (RuntimeException ex) {
				released = false;
				logger.warn(role.appName() + " did not release run " + runId + "; it will once the run is idle: "
						+ ex.getMessage());
			}
		}
		return released;
	}

	private AgentAnswer ask(Role role, String runId, String ownerId, AgentQuestion question) {
		AgentAnswer answer = this.questions.post()
			.uri(uri(role, runId, HostPaths.QUESTIONS, runId))
			.headers(h -> h.setBearerAuth(this.tokens.accessToken(ownerId)))
			.body(question)
			.retrieve()
			.body(AgentAnswer.class);
		return Objects.requireNonNull(answer, "The host answered nothing");
	}

	private void stopQuestion(Role role, String runId, String ownerId, String questionId) {
		this.client.delete()
			.uri(uri(role, runId, HostPaths.QUESTION, runId, questionId))
			.headers(h -> h.setBearerAuth(this.tokens.accessToken(ownerId)))
			.retrieve()
			.toBodilessEntity();
	}

	/**
	 * A {@link HostPaths path} of the host the run is pinned to.
	 */
	private URI uri(Role role, String runId, String path, Object... variables) {
		return UriComponentsBuilder.fromUri(baseUrl(role, runId))
			.path(path)
			.buildAndExpand(variables)
			.encode()
			.toUri();
	}

	/**
	 * The path below a base URL, which may have a path of its own.
	 */
	static URI resolve(URI base, String path) {
		String root = base.toString();
		root = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
		return URI.create(root + (path.startsWith("/") ? path : "/" + path));
	}

	private final class RemoteRunAgents implements RunAgents {

		private final String runId;

		private final String ownerId;

		private final Map<Role, AgentProfile> profiles = new ConcurrentHashMap<>();

		RemoteRunAgents(String runId, String ownerId) {
			this.runId = runId;
			this.ownerId = ownerId;
		}

		@Override
		public Agent<ImplementRequest, ChangeSummary> coder() {
			return agent(Role.CODER, ImplementRequest.class, ChangeSummary.class);
		}

		@Override
		public Agent<ReviewRequest, ReviewReport> reviewer() {
			return agent(Role.REVIEWER, ReviewRequest.class, ReviewReport.class);
		}

		@Override
		public Agent<DeployRequest, DeployResult> deployer() {
			return agent(Role.DEPLOYER, DeployRequest.class, DeployResult.class);
		}

		@Override
		public @Nullable AgentProfile profile(Role role) {
			return this.profiles.get(role);
		}

		/**
		 * The role's agent, keeping what its card says its agents run with.
		 * @throws TaskFailedException {@value #HOST_UNAVAILABLE} if the host doesn't answer
		 */
		private <I, O> Agent<I, O> agent(Role role, Class<I> input, Class<O> output) {
			AgentCard card = card(role, baseUrl(role, this.runId));
			AgentProfile profile = RemoteRoles.profile(card);
			if (profile != null) {
				this.profiles.put(role, profile);
			}
			else {
				this.profiles.remove(role);
			}
			return RemoteRoles.this.agent(role, this.runId, this.ownerId, input, output, card);
		}

		@Override
		public boolean release(@Nullable String repoName) {
			return RemoteRoles.this.release(this.runId, this.ownerId, repoName);
		}

		@Override
		public AgentAnswer ask(Role role, AgentQuestion question) {
			return RemoteRoles.this.ask(role, this.runId, this.ownerId, question);
		}

		@Override
		public void stopQuestion(Role role, String questionId) {
			RemoteRoles.this.stopQuestion(role, this.runId, this.ownerId, questionId);
		}

	}

}
