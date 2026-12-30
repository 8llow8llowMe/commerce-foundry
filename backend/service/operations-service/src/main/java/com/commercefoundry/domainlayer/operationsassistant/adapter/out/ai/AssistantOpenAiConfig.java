package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.properties.AiProperties;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantModelProcessor;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@Profile("assistant-openai")
@ConditionalOnProperty(name = "ai.enabled", havingValue = "true")
class AssistantOpenAiConfig {

    @Bean
    AssistantModelProcessor assistantModelProcessor(AiClient client, AiProperties properties, ObjectMapper mapper) {
        for (String feature : List.of(AssistantResponsesAdapter.CLASSIFICATION, AssistantResponsesAdapter.ROUTINE,
            AssistantResponsesAdapter.IMPORTANT, AssistantResponsesAdapter.FINANCIAL, AssistantResponsesAdapter.SALES_INTERPRETATION)) {
            var settings = properties.features().get(feature);
            if (settings == null || !"openai".equals(settings.provider())) {
                throw new IllegalStateException("OpenAI provider required for ai.features." + feature);
            }
        }
        return new AssistantModelProcessor(new AssistantResponsesAdapter(client, mapper));
    }
}
