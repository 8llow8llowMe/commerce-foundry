package com.commercefoundry.messaging.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.messaging.support.NoOpTransactionManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.config.SslConfigs;
import org.apache.kafka.common.config.types.Password;
import org.apache.kafka.common.security.JaasContext;
import org.apache.kafka.common.security.scram.ScramLoginModule;
import org.apache.kafka.common.security.ssl.DefaultSslEngineFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.PlatformTransactionManager;

class KafkaClientSecurityTest {

    private static final String USERNAME = "sample-user";
    private static final String PASSWORD = "sample\"\\;${kafka.test.replacement}password";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withUserConfiguration(MessagingConfigurer.class, MessagingPropertiesConfig.class)
        .withBean(PlatformTransactionManager.class, NoOpTransactionManager::new)
        .withPropertyValues(
            "commerce.messaging.enabled=true",
            "spring.kafka.bootstrap-servers=kafka.example.test:9093",
            "spring.kafka.admin.auto-create=false",
            "spring.kafka.security.protocol=${KAFKA_SECURITY_PROTOCOL:PLAINTEXT}"
        );

    @Test
    @DisplayName("Admin · Producer · Consumer가 동일한 SCRAM 자격 증명과 제공된 CA만 사용한다")
    void authenticatedClientsUseSharedSettings() throws IOException {
        String pem = new ClassPathResource("kafka-test-ca.txt").getContentAsString(StandardCharsets.US_ASCII);
        String encodedCa = Base64.getEncoder().encodeToString(pem.getBytes(StandardCharsets.US_ASCII));

        runner.withPropertyValues(
            "commerce.messaging.namespace=commerce-foundry.prod",
            "KAFKA_SECURITY_PROTOCOL=SASL_SSL",
            "KAFKA_SASL_MECHANISM=SCRAM-SHA-512",
            "KAFKA_SASL_USERNAME=" + USERNAME,
            "KAFKA_SASL_PASSWORD=" + PASSWORD,
            "kafka.test.replacement=wrong",
            "KAFKA_SSL_CA_BASE64=" + encodedCa,
            "spring.kafka.admin.properties[ssl.endpoint.identification.algorithm]=",
            "spring.kafka.producer.security.protocol=PLAINTEXT",
            "spring.kafka.consumer.properties[sasl.mechanism]=PLAIN"
        ).run(context -> {
            assertThat(context).hasNotFailed();
            ProducerFactory<?, ?> producer = context.getBean(ProducerFactory.class);
            ConsumerFactory<?, ?> consumer = context.getBean(ConsumerFactory.class);
            List<Map<String, Object>> configs = List.of(
                context.getBean(KafkaAdmin.class).getConfigurationProperties(),
                producer.getConfigurationProperties(),
                consumer.getConfigurationProperties()
            );
            for (Map<String, Object> config : configs) {
                assertThat(config)
                    .containsEntry(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, "SASL_SSL")
                    .containsEntry(SaslConfigs.SASL_MECHANISM, "SCRAM-SHA-512")
                    .containsEntry(SslConfigs.SSL_TRUSTSTORE_TYPE_CONFIG, "PEM")
                    .containsEntry(SslConfigs.SSL_TRUSTSTORE_CERTIFICATES_CONFIG, pem)
                    .containsEntry(SslConfigs.SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_CONFIG, "https")
                    .doesNotContainKey(SslConfigs.SSL_TRUSTSTORE_LOCATION_CONFIG);

                Map<String, Object> loginConfig = new HashMap<>(config);
                loginConfig.computeIfPresent(SaslConfigs.SASL_JAAS_CONFIG, (key, value) -> new Password((String) value));
                assertThat(JaasContext.loadClientContext(loginConfig).configurationEntries()).singleElement().satisfies(entry -> {
                    assertThat(entry.getLoginModuleName()).isEqualTo(ScramLoginModule.class.getName());
                    assertThat(entry.getOptions().get("username")).isEqualTo(USERNAME);
                    assertThat(entry.getOptions().get("password")).isEqualTo(PASSWORD);
                });
            }
            AdminClientConfig admin = new AdminClientConfig(configs.getFirst());
            try (DefaultSslEngineFactory engine = new DefaultSslEngineFactory()) {
                engine.configure(admin.values());
                assertThat(engine.truststore().size()).isEqualTo(1);
            }
        });
    }

    @Test
    @DisplayName("dev의 기존 PLAINTEXT 클라이언트에는 SASL · TLS 설정을 추가하지 않는다")
    void plaintextRemainsAvailableInDev() {
        runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("dev"))
            .withPropertyValues("commerce.messaging.namespace=commerce-foundry.dev")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(KafkaAdmin.class).getConfigurationProperties())
                    .containsEntry(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, "PLAINTEXT")
                    .doesNotContainKeys(SaslConfigs.SASL_JAAS_CONFIG, SslConfigs.SSL_TRUSTSTORE_CERTIFICATES_CONFIG);
            });
    }
}
