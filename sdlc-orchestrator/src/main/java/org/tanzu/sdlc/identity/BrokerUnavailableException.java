package org.tanzu.sdlc.identity;

import org.tanzu.sdlc.contract.FailureCodes;

/**
 * The credential broker failed to answer.
 */
public class BrokerUnavailableException extends RuntimeException {

	/** The failure code, the same a host fails its task with. */
	public static final String CODE = FailureCodes.BROKER_UNAVAILABLE;

	public BrokerUnavailableException(String message, Throwable cause) {
		super(message, cause);
	}

}
