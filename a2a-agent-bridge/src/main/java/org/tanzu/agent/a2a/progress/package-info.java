/**
 * A run's progress over A2A: the events the server forwards as {@code working} status
 * updates ({@link org.tanzu.agent.a2a.progress.EventCodec}, encoded per event type), and
 * their wire format ({@link org.tanzu.agent.a2a.progress.ProgressMessages}), which the
 * client decodes back into {@code AgentEvent}s.
 */
@NullMarked
package org.tanzu.agent.a2a.progress;

import org.jspecify.annotations.NullMarked;
