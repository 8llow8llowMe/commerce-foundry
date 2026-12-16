package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.security.internal.InternalTokenIssuerConfigurer;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * internal Feign 등록은 웹·JPA 슬라이스에서 빠지는 스캔 설정에 둔다.
 *
 * <p>{@code @EnableFeignClients} 는 붙은 클래스(중첩 클래스면 바깥 클래스) 이름으로 기본 설정 빈을 등록한다. 같은 클래스 안에 두 번 두면
 * 이름이 겹쳐 기동이 실패하므로 조건부 등록은 {@link SupportAiUsageFeignConfig} 처럼 별도 최상위 클래스로 둔다.
 */
@Configuration
@EnableFeignClients(clients = {SupportAssignmentEligibilityClient.class, SupportAiUsageMetricsClient.class, SupportAiFailureMetricsClient.class})
@Import(InternalTokenIssuerConfigurer.class)
public class SupportServiceFeignConfig {
}
