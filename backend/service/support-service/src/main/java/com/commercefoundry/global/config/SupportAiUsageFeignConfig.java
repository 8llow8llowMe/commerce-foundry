package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;

/**
 * AI 상담 응답을 켰을 때만 operations AI 사용량 원장 클라이언트를 등록한다 (#222).
 * {@link SupportServiceFeignConfig} 의 중첩 클래스로 두면 두 {@code @EnableFeignClients} 가 같은 기본 설정 빈 이름을 써서
 * {@code support.ai.enabled=true} 기동이 {@code BeanDefinitionOverrideException} 으로 실패한다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "support.ai", name = "enabled", havingValue = "true")
@EnableFeignClients(clients = SupportAiUsageClient.class)
public class SupportAiUsageFeignConfig {
}
