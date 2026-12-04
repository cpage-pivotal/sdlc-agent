package org.tanzu.sdlc.contract;

/**
 * How much a finding matters. {@link #HIGH} and {@link #CRITICAL} findings block the
 * change: they send it back to the coder.
 */
public enum Severity {

	INFO, LOW, MEDIUM, HIGH, CRITICAL;

	/**
	 * Whether a finding of this severity sends the change back to the coder.
	 */
	public boolean blocking() {
		return this.compareTo(HIGH) >= 0;
	}

}
