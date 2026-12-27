package org.tanzu.sdlc.question;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.identity.SignedInUser;
import org.tanzu.sdlc.run.Actor;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * A run's chat with its agents.
 *
 * <pre>
 * GET    /api/runs/{id}/questions         the chat, oldest first
 * POST   /api/runs/{id}/questions         {agent: coder | security | standards | deployer, question} → 202 Question
 * DELETE /api/runs/{id}/questions/{qid}   stops one that is being answered
 * </pre>
 *
 * The answers come on the run's stream, as events named {@value Questions#EVENT}.
 */
@RestController
@RequestMapping("/api/runs/{runId}/questions")
class QuestionController {

	private final Questions questions;

	QuestionController(Questions questions) {
		this.questions = questions;
	}

	@GetMapping
	List<Question> list(@PathVariable String runId, Authentication authentication) {
		return this.questions.list(SignedInUser.of(authentication), runId);
	}

	@PostMapping
	@ResponseStatus(HttpStatus.ACCEPTED)
	Question ask(@PathVariable String runId, @RequestBody NewQuestion request, Authentication authentication) {
		return this.questions.ask(SignedInUser.of(authentication), runId, request.agent(), request.question());
	}

	@DeleteMapping("/{questionId}")
	@ResponseStatus(HttpStatus.ACCEPTED)
	void stop(@PathVariable String runId, @PathVariable String questionId, Authentication authentication) {
		this.questions.stop(SignedInUser.of(authentication), runId, questionId);
	}

	record NewQuestion(@Nullable Actor agent, @Nullable String question) {
	}

}
