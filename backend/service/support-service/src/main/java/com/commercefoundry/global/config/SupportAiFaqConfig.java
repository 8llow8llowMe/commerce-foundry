package com.commercefoundry.global.config;

import com.commercefoundry.ai.config.AiConfigurer;
import com.commercefoundry.ai.config.AiPropertiesConfig;
import com.commercefoundry.ai.properties.AiProperties;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.FaqDecisionAiAdapter;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "support.ai", name = "enabled", havingValue = "true")
@Import({AiPropertiesConfig.class, AiConfigurer.class})
public class SupportAiFaqConfig {

    @Bean
    SmartInitializingSingleton supportAiFaqGuard(AiProperties ai) {
        return () -> {
            if (ai.maxRetries() != 0 || ai.allowUnmetered() || ai.refusalFallback() || ai.resolve(FaqDecisionAiAdapter.FEATURE).maxTokens() > 64) {
                throw new IllegalStateException("상담 FAQ AI는 1회 계량 호출과 64 출력 토큰 상한이 필요합니다.");
            }
        };
    }
}
