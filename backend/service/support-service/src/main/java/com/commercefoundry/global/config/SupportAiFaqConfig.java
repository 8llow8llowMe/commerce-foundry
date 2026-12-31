package com.commercefoundry.global.config;

import com.commercefoundry.ai.config.AiConfigurer;
import com.commercefoundry.ai.config.AiPropertiesConfig;
import com.commercefoundry.ai.properties.AiProperties;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.CatalogToolSelectionAiAdapter;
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

    /** 공개 상품 답변(#222)을 켤 때 도구 선택도 같은 출력 상한과 버전을 정한 프롬프트로 부르는지 본다. 나머지 호출 조건은 위 가드가 본다. */
    @Bean
    @ConditionalOnProperty(prefix = "support.catalog-answer", name = "enabled", havingValue = "true")
    SmartInitializingSingleton supportAiCatalogGuard(AiProperties ai) {
        return () -> {
            var feature = ai.features().get(CatalogToolSelectionAiAdapter.FEATURE);
            if (feature == null || feature.promptVersion() == null || ai.resolve(CatalogToolSelectionAiAdapter.FEATURE).maxTokens() > 64) {
                throw new IllegalStateException("상담 공개 상품 답변은 ai.features.support-catalog 의 prompt-version 과 64 이하 max-tokens 가 필요합니다.");
            }
        };
    }
}
