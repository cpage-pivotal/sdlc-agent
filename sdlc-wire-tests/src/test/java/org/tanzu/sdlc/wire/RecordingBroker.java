package org.tanzu.sdlc.wire;

import java.text.ParseException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import com.nimbusds.jwt.SignedJWT;
import org.tanzu.sdlc.broker.CredentialBroker;

/**
 * The credential broker as one host sees it: it exchanges the user's forwarded token for
 * a delegation, and answers each system's credential for whoever the delegation names.
 * Every user has granted everything. It records what it was asked, so a test can tell
 * which host acted for whom, with which systems.
 */
final class RecordingBroker implements CredentialBroker {

	/** Where cloud-foundry-mcp is, as the broker answers it with the credential. */
	static final String CF_MCP_URL = "https://cloud-foundry-mcp.example.com/mcp";

	private final String host;

	private final AtomicInteger delegationCount = new AtomicInteger();

	private final Map<String, String> subjects = new ConcurrentHashMap<>();

	final List<Exchange> exchanges = new CopyOnWriteArrayList<>();

	final List<Access> accesses = new CopyOnWriteArrayList<>();

	RecordingBroker(String host) {
		this.host = host;
	}

	@Override
	public Delegation createDelegation(String userJwt, List<String> allowedSystems) {
		String subject;
		try {
			subject = SignedJWT.parse(userJwt).getJWTClaimsSet().getSubject();
		}
		catch (ParseException ex) {
			throw new BrokerException("Not a JWT", ex);
		}
		this.exchanges.add(new Exchange(userJwt, subject, List.copyOf(allowedSystems)));
		String token = "delegation-" + this.host + "-" + this.delegationCount.incrementAndGet();
		this.subjects.put(token, subject);
		return new Delegation(token, Instant.now().plusSeconds(3600));
	}

	@Override
	public CredentialResponse requestAccess(String targetSystem, String delegationToken) {
		String subject = this.subjects.get(delegationToken);
		if (subject == null) {
			throw new BrokerException("Unknown delegation");
		}
		this.accesses.add(new Access(targetSystem, subject));
		String token = targetSystem + "-token-" + subject;
		return new ResourceAccessToken(token, Instant.now().plusSeconds(3600), "Authorization", "Bearer " + token,
				"cloud-foundry".equals(targetSystem) ? CF_MCP_URL : null);
	}

	@Override
	public Map<String, Boolean> grants(String delegationToken) {
		return List.of("github", "cloud-foundry").stream().collect(Collectors.toMap(s -> s, s -> true));
	}

	/**
	 * A user's token exchanged for a delegation.
	 */
	record Exchange(String userJwt, String subject, List<String> systems) {

	}

	/**
	 * A credential asked for, for the user a delegation names.
	 */
	record Access(String system, String subject) {

	}

}
