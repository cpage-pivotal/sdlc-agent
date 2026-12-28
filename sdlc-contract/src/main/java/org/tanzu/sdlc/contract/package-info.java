/**
 * The values the orchestrator and the agent hosts exchange, and the names they must agree
 * on. Each value travels as the one data part of an A2A message or artifact, read and
 * written with the receiver's JSON mapper, so these are plain records: no Spring, no
 * Jackson annotations.
 *
 * <p>
 * Lists are never null: a missing list reads as empty.
 */
@NullMarked
package org.tanzu.sdlc.contract;

import org.jspecify.annotations.NullMarked;
