package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionOverrideException;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.ConfigurationClassPostProcessor;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.env.MockEnvironment;

/**
 * support-service 의 internal Feign 등록이 운영 기동과 같은 조건(빈 정의 덮어쓰기 금지)에서 겹치지 않는지 본다 (#222).
 * 클라이언트 인스턴스는 만들지 않고 설정 클래스 해석 · 빈 정의 등록까지만 실행한다.
 */
class SupportFeignConfigRegistrationTest {

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("AI 상담을 켜도 Feign 기본 설정 빈 이름이 겹치지 않고, 켰을 때만 AI 사용량 원장 클라이언트가 등록된다")
    void aiUsageClientRegistersOnlyWhenEnabledWithoutDuplicateDefinitions(boolean aiEnabled) {
        DefaultListableBeanFactory registry = register(aiEnabled, SupportServiceFeignConfig.class, SupportAiUsageFeignConfig.class);

        List<String> names = List.of(registry.getBeanDefinitionNames());
        assertThat(names).contains(SupportAssignmentEligibilityClient.class.getName(), SupportAiUsageMetricsClient.class.getName(),
            SupportAiFailureMetricsClient.class.getName());
        if (aiEnabled) {
            assertThat(names).contains(SupportAiUsageClient.class.getName());
        } else {
            assertThat(names).doesNotContain(SupportAiUsageClient.class.getName());
        }
    }

    @Test
    @DisplayName("한 클래스와 그 중첩 클래스에 @EnableFeignClients 를 두면 기본 설정 빈 이름이 겹쳐 등록이 실패한다 — 별도 최상위 클래스로 두는 이유")
    void nestedEnableFeignClientsCollideOnTheDefaultConfigurationName() {
        assertThatThrownBy(() -> register(true, LegacyNestedFeignRegistration.class, LegacyNestedFeignRegistration.Inner.class))
            .isInstanceOf(BeanDefinitionOverrideException.class)
            .hasMessageContaining("default." + LegacyNestedFeignRegistration.class.getName() + ".FeignClientSpecification");
    }

    private static DefaultListableBeanFactory register(boolean aiEnabled, Class<?>... configurations) {
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
        registry.setAllowBeanDefinitionOverriding(false);
        for (Class<?> configuration : configurations) {
            registry.registerBeanDefinition(configuration.getName(), new AnnotatedGenericBeanDefinition(configuration));
        }
        ConfigurationClassPostProcessor parser = new ConfigurationClassPostProcessor();
        parser.setEnvironment(new MockEnvironment().withProperty("support.ai.enabled", Boolean.toString(aiEnabled)));
        parser.setResourceLoader(new DefaultResourceLoader());
        parser.setBeanClassLoader(SupportFeignConfigRegistrationTest.class.getClassLoader());
        parser.postProcessBeanDefinitionRegistry(registry);
        return registry;
    }
}

/**
 * 수정 전 {@code SupportServiceFeignConfig} 구조의 재현 — 최상위 클래스와 그 중첩 클래스가 각각 {@code @EnableFeignClients} 를 단다.
 * 바깥 클래스가 최상위여야 두 기본 설정 빈 이름이 같아진다(중첩 클래스는 바깥 클래스 이름을 쓴다).
 * 다른 시험의 컴포넌트 스캔에 잡히지 않게 {@code @Configuration} 을 달지 않고, 시험에서 두 클래스를 직접 등록한다.
 */
@EnableFeignClients(clients = SupportAssignmentEligibilityClient.class)
class LegacyNestedFeignRegistration {

    @EnableFeignClients(clients = SupportAiUsageClient.class)
    static class Inner {
    }
}
