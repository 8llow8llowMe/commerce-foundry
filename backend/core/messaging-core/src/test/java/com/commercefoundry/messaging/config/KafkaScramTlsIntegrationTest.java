package com.commercefoundry.messaging.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.commercefoundry.messaging.support.NoOpTransactionManager;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.SaslAuthenticationException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.DockerClientFactory;

class KafkaScramTlsIntegrationTest {

    @TempDir
    static Path certificatesDirectory;

    private static ScramTlsKafkaContainer broker;

    @BeforeAll
    static void startBroker() throws Exception {
        assumeTrue("true".equalsIgnoreCase(System.getenv("CI")) || DockerClientFactory.instance().isDockerAvailable(),
            "이 통합 테스트에는 로컬 Docker가 필요합니다");
        broker = new ScramTlsKafkaContainer(certificatesDirectory);
        broker.start();
    }

    @AfterAll
    static void stopBroker() {
        if (broker != null) {
            broker.stop();
        }
    }

    @Test
    @Timeout(50)
    @DisplayName("Admin, Producer, Consumer가 실제 SASL_SSL 브로커에서 SCRAM 인증 후 메시지를 왕복한다")
    @SuppressWarnings("unchecked")
    void roundTripsThroughAuthenticatedBroker() {
        String topic = "messaging-security-integration";
        String key = "synthetic-key";
        String payload = "synthetic-message";

        contextWithPassword(broker.password()).run(context -> {
            assertThat(context).hasNotFailed();

            KafkaAdmin admin = context.getBean(KafkaAdmin.class);
            admin.setOperationTimeout(10);
            admin.createOrModifyTopics(new NewTopic(topic, 1, (short) 1));
            assertThat(admin.describeTopics(topic)).containsKey(topic);

            KafkaTemplate<String, String> template = context.getBean(KafkaTemplate.class);
            var sent = template.send(topic, key, payload).get(10, TimeUnit.SECONDS).getRecordMetadata();
            ConsumerFactory<String, String> consumerFactory = context.getBean(ConsumerFactory.class);
            try (Consumer<String, String> consumer = consumerFactory.createConsumer("messaging-security-integration")) {
                TopicPartition partition = new TopicPartition(topic, sent.partition());
                consumer.assign(List.of(partition));
                consumer.seekToBeginning(List.of(partition));
                ConsumerRecord<String, String> received = KafkaTestUtils.getSingleRecord(
                    consumer, topic, Duration.ofSeconds(10));
                assertThat(received.key()).isEqualTo(key);
                assertThat(received.value()).isEqualTo(payload);
                assertThat(received.partition()).isEqualTo(sent.partition());
                assertThat(received.offset()).isEqualTo(sent.offset());
            }
        });
    }

    @Test
    @Timeout(25)
    @DisplayName("신뢰된 서버 CA가 있어도 SCRAM 비밀번호가 틀리면 인증이 거부된다")
    void rejectsIncorrectPassword() {
        contextWithPassword("incorrect-" + broker.password()).run(context -> {
            assertThat(context).hasNotFailed();

            KafkaAdmin configuredAdmin = context.getBean(KafkaAdmin.class);
            Admin client = Admin.create(configuredAdmin.getConfigurationProperties());
            try {
                assertThatThrownBy(() -> client.describeCluster().nodes().get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(SaslAuthenticationException.class);
            } finally {
                client.close(Duration.ofSeconds(3));
            }
        });
    }

    private ApplicationContextRunner contextWithPassword(String password) {
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
            .withUserConfiguration(MessagingConfigurer.class, MessagingPropertiesConfig.class)
            .withBean(PlatformTransactionManager.class, NoOpTransactionManager::new)
            .withInitializer(context -> context.getEnvironment().setActiveProfiles("test"))
            .withPropertyValues(
                "commerce.messaging.enabled=true",
                "commerce.messaging.namespace=commerce-foundry.test",
                "spring.kafka.admin.auto-create=false",
                "spring.kafka.bootstrap-servers=" + broker.bootstrapServers(),
                "commerce.messaging.outbox.relay.publish-timeout=10s",
                "spring.kafka.consumer.enable-auto-commit=false",
                "spring.kafka.consumer.auto-offset-reset=earliest",
                "KAFKA_SECURITY_PROTOCOL=SASL_SSL",
                "KAFKA_SASL_MECHANISM=SCRAM-SHA-512",
                "KAFKA_SASL_USERNAME=" + broker.username(),
                "KAFKA_SASL_PASSWORD=" + password,
                "KAFKA_SSL_CA_BASE64=" + broker.encodedCa()
            );
    }
}
