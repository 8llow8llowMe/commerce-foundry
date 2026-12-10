package com.commercefoundry.messaging.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.commercefoundry.messaging.properties.MessagingProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.config.SslConfigs;
import org.apache.kafka.common.config.types.Password;
import org.apache.kafka.common.security.JaasContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.ProducerFactory;

class KafkaRuntimeAuthProfileTest {

    private static final String BOOTSTRAP = "127.0.0.1:1";

    @ParameterizedTest(name = "SCRAM/TLS: {0} {1}")
    @MethodSource("serviceProfiles")
    void authenticatedProfileConfiguresAllThreeClients(String service, String profile) throws IOException {
        String username = "fixture-" + profile + "-user";
        String password = "fixture-" + profile + "-password";
        String ca = new ClassPathResource("kafka-test-ca.txt").getContentAsString(StandardCharsets.US_ASCII);
        String encodedCa = Base64.getEncoder().encodeToString(ca.getBytes(StandardCharsets.US_ASCII));

        enabledMessaging(service, profile, Map.of(
            "KAFKA_SECURITY_PROTOCOL", "SASL_SSL",
            "KAFKA_SASL_MECHANISM", "SCRAM-SHA-512",
            "KAFKA_SASL_USERNAME", username,
            "KAFKA_SASL_PASSWORD", password,
            "KAFKA_SSL_CA_BASE64", encodedCa
        )).run(context -> {
            assertProfile(context, service, profile);
            assertThat(context.getEnvironment().getProperty("spring.kafka.security.protocol")).isEqualTo("SASL_SSL");
            for (var properties : clientProperties(context)) {
                assertThat(properties)
                    .containsEntry(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, List.of(BOOTSTRAP))
                    .containsEntry(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, "SASL_SSL")
                    .containsEntry(SaslConfigs.SASL_MECHANISM, "SCRAM-SHA-512")
                    .containsEntry(SslConfigs.SSL_TRUSTSTORE_TYPE_CONFIG, "PEM")
                    .containsEntry(SslConfigs.SSL_TRUSTSTORE_CERTIFICATES_CONFIG, ca)
                    .containsEntry(SslConfigs.SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_CONFIG, "https");
                var jaas = JaasContext.loadClientContext(Map.of(
                    SaslConfigs.SASL_JAAS_CONFIG, new Password((String) properties.get(SaslConfigs.SASL_JAAS_CONFIG))));
                assertThat(jaas.configurationEntries()).singleElement().satisfies(entry -> {
                    assertThat(entry.getOptions().get("username")).isEqualTo(username);
                    assertThat(entry.getOptions().get("password")).isEqualTo(password);
                });
            }
        });
    }

    @ParameterizedTest(name = "인증값 누락: {0} {1}")
    @MethodSource("serviceProfiles")
    void missingScramAndCaValuesFailDuringStartup(String service, String profile) {
        enabledMessaging(service, profile, Map.of("KAFKA_SECURITY_PROTOCOL", "SASL_SSL")).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContainingAll("Kafka 메시징 설정이 기동 조건에 맞지 않습니다",
                    "KAFKA_SASL_MECHANISM", "KAFKA_SASL_USERNAME", "KAFKA_SASL_PASSWORD", "KAFKA_SSL_CA_BASE64")
                .hasMessageNotContaining(BOOTSTRAP)
                .hasNoCause();
        });
    }

    @ParameterizedTest(name = "PLAINTEXT: {0} {1}")
    @MethodSource("serviceProfiles")
    void plaintextWorksWhenAuthenticationIsUnconfigured(String service, String profile) {
        enabledMessaging(service, profile, Map.of()).run(context -> {
            assertProfile(context, service, profile);
            for (var properties : clientProperties(context)) {
                assertThat(properties)
                    .containsEntry(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, "PLAINTEXT")
                    .doesNotContainKeys(SaslConfigs.SASL_JAAS_CONFIG, SslConfigs.SSL_TRUSTSTORE_CERTIFICATES_CONFIG);
            }
        });
    }

    @ParameterizedTest(name = "메시징 기본 비활성: {0} test")
    @MethodSource("services")
    void testProfileStartsWithMessagingDisabledAndNoCredentials(String service) {
        runner(service, "test", Map.of("KAFKA_SECURITY_PROTOCOL", "SASL_SSL")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("test");
            assertThat(context.getEnvironment().getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("create-drop");
            assertThat(context.getBean(MessagingProperties.class).enabled()).isFalse();
        });
    }

    private static ApplicationContextRunner enabledMessaging(String service, String profile, Map<String, Object> authentication) {
        var values = new HashMap<>(authentication);
        values.put("MESSAGING_ENABLED", "true");
        values.put("KAFKA_NAMESPACE", "commerce-foundry." + profile);
        values.put("KAFKA_BOOTSTRAP_SERVERS", BOOTSTRAP);
        var runner = runner(service, profile, values);
        // 일부 application-test.yml은 메시징을 명시적으로 끈다. 합성 인증을 확인할 때만 시험에서 켠다.
        return "test".equals(profile) ? runner.withPropertyValues("commerce.messaging.enabled=true") : runner;
    }

    private static ApplicationContextRunner runner(String service, String profile, Map<String, Object> values) {
        Path directory = Path.of("..", "..", "service", service + "-service").toAbsolutePath().normalize();
        String mainResources = directory.resolve("src/main/resources").toUri().toString();
        String testResources = directory.resolve("src/test/resources").toUri().toString();
        var environment = new HashMap<>(values);
        environment.put("SPRING_PROFILES_ACTIVE", profile);
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
            .withUserConfiguration(MessagingPropertiesConfig.class, GuardConfiguration.class)
            .withPropertyValues("spring.config.location=" + mainResources + ";" + testResources)
            .withInitializer(context -> {
                var sources = context.getEnvironment().getPropertySources();
                sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                String systemEnvironment = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
                sources.replace(systemEnvironment, new SystemEnvironmentPropertySource(systemEnvironment, environment));
                new ConfigDataApplicationContextInitializer().initialize(context);
            });
    }

    private static void assertProfile(AssertableApplicationContext context, String service, String profile) {
        assertThat(context).hasNotFailed();
        assertThat(context.getEnvironment().getActiveProfiles()).containsExactly(profile);
        assertThat(context.getEnvironment().getProperty("spring.jpa.hibernate.ddl-auto"))
            .isEqualTo("dev".equals(profile) ? "update" : "create-drop");
        assertThat(context.getEnvironment().getProperty("spring.kafka.admin.auto-create", Boolean.class)).isFalse();
        var messaging = context.getBean(MessagingProperties.class);
        assertThat(messaging.enabled()).isTrue();
        assertThat(messaging.service()).isEqualTo(service);
        assertThat(messaging.namespace()).isEqualTo("commerce-foundry." + profile);
    }

    private static List<Map<String, Object>> clientProperties(AssertableApplicationContext context) {
        ProducerFactory<?, ?> producer = context.getBean(ProducerFactory.class);
        ConsumerFactory<?, ?> consumer = context.getBean(ConsumerFactory.class);
        return List.of(context.getBean(KafkaAdmin.class).getConfigurationProperties(),
            producer.getConfigurationProperties(), consumer.getConfigurationProperties());
    }

    private static Stream<Arguments> serviceProfiles() {
        return services().flatMap(service -> Stream.of("dev", "test").map(profile -> arguments(service, profile)));
    }

    private static Stream<String> services() {
        return Stream.of("auth", "operations", "order", "payment", "product", "support");
    }

    @Configuration(proxyBeanMethods = false)
    static class GuardConfiguration {
        // 기동 가드와 Boot 클라이언트 설정만 연결하고 토픽 확인 및 리스너 시작은 수행하지 않는다.
        @Bean
        static MessagingStartupGuard messagingStartupGuard(ConfigurableEnvironment environment) {
            return MessagingConfigurer.messagingStartupGuard(environment);
        }
    }
}
