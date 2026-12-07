package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.security.internal.InternalTokenIssuerConfigurer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** internal Feign 등록은 웹·JPA 슬라이스에서 빠지는 스캔 설정에 둔다. */
@Configuration
@EnableFeignClients(clients = {SupportAssignmentEligibilityClient.class, SupportAiUsageMetricsClient.class})
@Import(InternalTokenIssuerConfigurer.class)
public class SupportServiceFeignConfig {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "support.ai", name = "enabled", havingValue = "true")
    @EnableFeignClients(clients = SupportAiUsageClient.class)
    static class AiUsageFeignConfig {
    }
}
