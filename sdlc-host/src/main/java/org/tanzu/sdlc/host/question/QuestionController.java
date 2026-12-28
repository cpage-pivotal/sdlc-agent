package org.tanzu.sdlc.host.question;

import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.HostPaths;
import org.tanzu.sdlc.host.identity.RunUser;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The orchestrator's questions to the agents of a run, with the user's bearer. Not an A2A
 * task: a question is no part of the pipeline, and nothing in the run waits for it.
 */
@RestController
class QuestionController {

	private final Questions questions;

	QuestionController(Questions questions) {
		this.questions = questions;
	}

	/** Answers once the agent has, which can take {@code sdlc.questions.timeout}. */
	@PostMapping(HostPaths.QUESTIONS)
	AgentAnswer ask(@PathVariable String runId, @RequestBody AgentQuestion question, Authentication authentication) {
		return this.questions.ask(runId, RunUser.of(authentication), question);
	}

	@DeleteMapping(HostPaths.QUESTION)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void stop(@PathVariable String runId, @PathVariable String questionId, Authentication authentication) {
		this.questions.stop(runId, RunUser.of(authentication), questionId);
	}

	@ExceptionHandler(Questions.NotTheOwnerException.class)
	@ResponseStatus(HttpStatus.FORBIDDEN)
	void notTheOwner() {
	}

}
