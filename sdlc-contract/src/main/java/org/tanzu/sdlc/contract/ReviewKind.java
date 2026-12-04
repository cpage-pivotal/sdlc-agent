package org.tanzu.sdlc.contract;

/**
 * The independent reviews every change gets, each by its own reviewer.
 */
public enum ReviewKind {

	/** Vulnerabilities, secrets, unsafe input handling. */
	SECURITY,

	/** Readability, conventions, tests. */
	STYLE

}
