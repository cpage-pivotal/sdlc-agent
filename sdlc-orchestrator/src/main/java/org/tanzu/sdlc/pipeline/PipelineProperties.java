package org.tanzu.sdlc.pipeline;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How runs go.
 *
 * @param maxReviewRounds how many times the reviewers may send a change back before it
 * goes to the approver anyway, with its blocking findings shown as still open
 * @param draftPullRequests open pull requests as drafts
 */
@ConfigurationProperties("sdlc.pipeline")
public record PipelineProperties(@DefaultValue("3") int maxReviewRounds, @DefaultValue("false") boolean draftPullRequests) {

	public PipelineProperties {
		if (maxReviewRounds < 0) {
			throw new IllegalArgumentException("sdlc.pipeline.max-review-rounds can't be negative");
		}
	}

}
