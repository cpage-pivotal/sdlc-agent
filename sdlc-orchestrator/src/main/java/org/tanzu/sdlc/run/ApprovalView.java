package org.tanzu.sdlc.run;

import java.util.List;

import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.pipeline.ApprovalPacket;

/**
 * What the approval panel shows: the change up for approval, its reviews and its dev
 * deployment, with what the panel would otherwise work out.
 *
 * @param packet the run's approval packet
 * @param unresolved whether findings that should block are still open
 * @param blockingFindings those findings
 * @param standards the versions of the standards the reviews applied
 */
public record ApprovalView(ApprovalPacket packet, boolean unresolved, List<Finding> blockingFindings,
		List<String> standards) {

	static ApprovalView of(ApprovalPacket packet) {
		return new ApprovalView(packet, packet.unresolved(), packet.verdict().blockingFindings(), packet.standards());
	}

}
