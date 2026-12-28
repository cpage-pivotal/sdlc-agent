package org.tanzu.sdlc.identity;

import java.net.URI;
import java.util.List;

import org.tanzu.sdlc.contract.FailureCodes;

/**
 * The user hasn't granted one or more systems to the credential broker, which a run
 * needs: they grant them on the broker's page, then try again.
 */
public class GrantRequiredException extends RuntimeException {

	/** The failure code, the same a host fails its task with. */
	public static final String CODE = FailureCodes.USER_DELEGATION_REQUIRED;

	private final List<String> systems;

	private final URI grantUrl;

	public GrantRequiredException(List<String> systems, URI grantUrl) {
		super("Grant " + String.join(", ", systems) + " to the credential broker first: " + grantUrl);
		this.systems = List.copyOf(systems);
		this.grantUrl = grantUrl;
	}

	/**
	 * The systems not granted.
	 */
	public List<String> systems() {
		return this.systems;
	}

	/**
	 * The broker's page where the user grants them.
	 */
	public URI grantUrl() {
		return this.grantUrl;
	}

}
