package org.tanzu.sdlc.triage;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Triage by the chat model when one is configured (a bound Tanzu AI Models service, or
 * {@code OPENAI_API_KEY}), and directly from the ticket otherwise.
 * {@code sdlc.triage.use-model=false} turns the model off.
 */
@Configuration(proxyBeanMethods = false)
class TriageConfiguration {

	private static final Log logger = LogFactory.getLog(TriageConfiguration.class);

	@Bean
	Triage triage(ObjectProvider<ChatModel> model, Environment environment) {
		boolean wanted = environment.getProperty("sdlc.triage.use-model", Boolean.class, true);
		ChatModel chatModel = model.getIfAvailable();
		if (wanted && chatModel != null
				&& TanzuAiModels.configured(environment.getProperty("spring.ai.openai.api-key"))) {
			return new ModelTriage(chatModel);
		}
		logger.info("Triage uses each ticket as written: no chat model is configured "
				+ "(bind a Tanzu AI Models service, or set OPENAI_API_KEY)");
		return new DirectTriage();
	}

}
