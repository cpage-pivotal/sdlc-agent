package org.tanzu.sdlc.host.question;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param timeout how long an agent has to answer a question before it is stopped
 */
@ConfigurationProperties("sdlc.questions")
public record QuestionProperties(@DefaultValue("2m") Duration timeout) {

}
