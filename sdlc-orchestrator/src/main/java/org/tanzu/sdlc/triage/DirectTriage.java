package org.tanzu.sdlc.triage;

import java.util.List;

import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.ticket.Ticket;

import org.springframework.ai.agent.ExecutionContext;

/**
 * Triage without a model: the ticket is the brief, as written. What a run gets when no
 * chat model is configured (locally, in tests); the coder then works from the issue
 * itself.
 */
public class DirectTriage implements Triage {

	@Override
	public Plan plan(Ticket ticket, ExecutionContext context) {
		return new Plan(ticket.repo(), ticket.title(), summary(ticket), List.of(), ticket.issueUrl());
	}

	/**
	 * The ticket's text, or its title when it has none.
	 */
	static String summary(Ticket ticket) {
		return ticket.text().isEmpty() ? ticket.title() : ticket.text();
	}

}
