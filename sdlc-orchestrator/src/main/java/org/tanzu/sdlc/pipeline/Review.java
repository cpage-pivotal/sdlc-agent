package org.tanzu.sdlc.pipeline;

import org.tanzu.sdlc.contract.ReviewReport;

/**
 * One reviewer's report on a change: the output of a branch of the {@code reviews} node,
 * which carries the change along, since a parallel node's combiner sees only its
 * branches' outputs.
 */
public record Review(Change change, ReviewReport report) {

}
