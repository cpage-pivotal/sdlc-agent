package org.tanzu.sdlc.contract;

/**
 * The independent reviews every change gets, each by its own reviewer.
 */
public enum ReviewKind {

	/** Vulnerabilities, secrets, unsafe input handling. */
	SECURITY,

	/**
	 * The organization's standards, the same for every repository, as its skills write
	 * them down. A repository's own conventions are its build's to enforce, not this
	 * review's.
	 */
	STANDARDS

}
