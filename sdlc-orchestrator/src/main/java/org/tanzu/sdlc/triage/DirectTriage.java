package org.tanzu.sdlc.triage;

import java.util.List;

import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.ticket.Ticket;

import org.springframework.ai.agent.ExecutionContext;

/**
 * Triage without a model: the ticket is the brief, as written. What a run gets when no
 * chat model is configured (locally, in tests); the coder then works from the issue
 * itself.
 */
public class DirectTriage implements Triage {

	/** The runtime of triage without a model. */
	public static final String RUNTIME = "direct";

	private static final AgentProfile PROFILE = new AgentProfile(RUNTIME, null, null, null, List.of(), null,
			List.of());

	@Override
	public Plan plan(Ticket ticket, ExecutionContext context) {
		return new Plan(ticket.repo(), ticket.title(), summary(ticket), List.of(), ticket.issueUrl());
	}

	@Override
	public AgentProfile profile() {
		return PROFILE;
	}

	/**
	 * The ticket's text, or its title when it has none.
	 */
	static String summary(Ticket ticket) {
		return ticket.text().isEmpty() ? ticket.title() : ticket.text();
	}

}
