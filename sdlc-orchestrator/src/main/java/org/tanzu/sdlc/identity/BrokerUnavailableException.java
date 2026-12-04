package org.tanzu.sdlc.identity;

/**
 * The credential broker failed to answer.
 */
public class BrokerUnavailableException extends RuntimeException {

	/** The failure code, the same a host fails its task with. */
	public static final String CODE = "broker_unavailable";

	public BrokerUnavailableException(String message, Throwable cause) {
		super(message, cause);
	}

}
