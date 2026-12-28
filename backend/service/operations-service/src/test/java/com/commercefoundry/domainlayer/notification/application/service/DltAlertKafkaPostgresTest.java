package com.commercefoundry.domainlayer.notification.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.when;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.DltAlertStateRepository;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.DltPartitionCheckpointRepository;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.NotificationRepository;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.model.NotificationPush;
import com.commercefoundry.domainlayer.notification.application.model.NotificationStream;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.messaging.event.TopicNames;
import com.commercefoundry.messaging.support.MessagingKafkaContainers;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "commerce.messaging.enabled=true", "commerce.messaging.namespace=dlt.test",
    "operations.notifications.dlt-alert.enabled=true", "operations.notifications.dlt-alert.member-withdrawn-enabled=true",
    "operations.jobs.worker.enabled=false", "commerce.messaging.outbox.relay.enabled=false"})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DltAlertKafkaPostgresTest {
    private static final String ORDER_PAID_DLT = "order.order-paid.dlt";
    private static final String ORDER_REJECTED_DLT = "order.order-payment-rejected.dlt";
    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");
    @Container
    static final KafkaContainer KAFKA = MessagingKafkaContainers.kafka();

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) throws Exception {
        try (var admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            var topics = new java.util.ArrayList<>(DltAlertEventFacade.TOPICS);
            topics.add("operations.job-run");
            topics.add(DltAlertEventFacade.MEMBER_WITHDRAWN_TOPIC);
            admin.createTopics(topics.stream()
                .map(t -> new NewTopic("dlt.test." + t, ORDER_PAID_DLT.equals(t) ? 2 : 1, (short) 1))
                .toList()).all().get(20, TimeUnit.SECONDS);
        }
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @MockitoBean NotificationRecipientPort recipients;
    @Autowired NotificationPushPort push;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired NotificationRepository notifications;
    @Autowired DltAlertStateRepository states;
    @Autowired DltPartitionCheckpointRepository checkpoints;
    @Autowired TopicNames topicNames;

    @BeforeEach
    void resetData() {
        checkpoints.deleteAll();
        states.deleteAll();
        notifications.deleteAll();
    }

    @Test
    void kafkaCommitsNotificationBeforeDeliveringSseMessage() throws Exception {
        when(recipients.findAllActiveAdminIds()).thenReturn(List.of(7L));
        var received = new LinkedBlockingQueue<NotificationPush>();
        NotificationStream stream = message -> {
            assertThat(notifications.count()).isEqualTo(1);
            received.add(message);
        };
        push.register(7, stream);
        try {
            kafka.send("dlt.test.payment.payment-approved.dlt", "private-key", "private-body").get(10, TimeUnit.SECONDS);
            assertThat(received.poll(20, TimeUnit.SECONDS)).isNotNull();
            assertThat(notifications.findAll()).singleElement().satisfies(n -> assertThat(n.getSourceType()).isEqualTo("DLT_ALERT"));
        } finally {
            push.unregister(7, stream);
        }
    }

    /** 억제 시간 안의 두 번째 실패는 알림을 더 만들지 않는다. */
    @Test
    void memberWithdrawnFailuresLeaveOneNotificationWithinSuppression() throws Exception {
        when(recipients.findAllActiveAdminIds()).thenReturn(List.of(7L));
        var partition = new TopicPartition(topicNames.qualified(DltAlertEventFacade.MEMBER_WITHDRAWN_TOPIC), 0);
        try (var admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            send(partition);
            long repeated = send(partition);
            awaitAcknowledged(admin, partition, repeated);
            assertCheckpoint(partition, repeated);
        }
        assertThat(notifications.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getSeverity()).isEqualTo(NotificationSeverity.WARNING);
            assertThat(row.getTitle()).contains("탈퇴한 회원").doesNotContain("member", "dlt", "synthetic");
            assertThat(row.getLinkPath()).isNull();
        });
    }

    @Test
    void recipientFailureLeavesBrokerOffsetPendingThenRedeliveryRespectsTopicAndPartitionScopes() throws Exception {
        String paid = topicNames.qualified(ORDER_PAID_DLT);
        String rejected = topicNames.qualified(ORDER_REJECTED_DLT);
        var recipientsUnavailable = new AtomicBoolean();
        var failedLookups = new CountDownLatch(2);
        when(recipients.findAllActiveAdminIds()).thenAnswer(call -> {
            if (recipientsUnavailable.get()) {
                failedLookups.countDown();
                throw new IllegalStateException("synthetic recipient outage");
            }
            return List.of(7L);
        });

        var received = new LinkedBlockingQueue<NotificationPush>();
        NotificationStream stream = received::add;
        push.register(7, stream);
        try (var admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            var first = new TopicPartition(paid, 0);
            var second = new TopicPartition(paid, 1);
            var otherTopic = new TopicPartition(rejected, 0);
            long openedOffset = send(first);
            awaitAcknowledged(admin, first, openedOffset);
            var opened = received.poll(20, TimeUnit.SECONDS);
            assertThat(opened).isNotNull();
            var paidState = states.findById(paid).orElseThrow();

            long suppressedOffset = send(first);
            awaitAcknowledged(admin, first, suppressedOffset);
            assertThat(suppressedOffset).isGreaterThan(openedOffset);
            assertCheckpoint(first, suppressedOffset);
            assertThat(notifications.count()).isEqualTo(1);

            recipientsUnavailable.set(true);
            long pendingOffset = send(second);
            // Observe the retry while still unavailable, after the first failure has been handled.
            assertThat(failedLookups.await(30, TimeUnit.SECONDS)).isTrue();
            assertThat(pendingOffset).isLessThan(suppressedOffset);
            assertThat(committedOffset(admin, second)).isNull();
            assertThat(checkpoints.findByTopicAndPartitionNumber(paid, 1)).isEmpty();
            assertCheckpoint(first, suppressedOffset);
            assertThat(states.findById(paid).orElseThrow().getVersion()).isEqualTo(paidState.getVersion());
            assertThat(notifications.count()).isEqualTo(1);
            assertThat(received).isEmpty();

            recipientsUnavailable.set(false);
            // No second send: Kafka must redeliver the same pending record.
            awaitAcknowledged(admin, second, pendingOffset);
            assertCheckpoint(second, pendingOffset);
            assertCheckpoint(first, suppressedOffset);
            assertThat(states.findById(paid).orElseThrow().getLastNotifiedAt()).isEqualTo(paidState.getLastNotifiedAt());
            assertThat(notifications.count()).isEqualTo(1);
            assertThat(received).isEmpty();

            long otherOffset = send(otherTopic);
            awaitAcknowledged(admin, otherTopic, otherOffset);
            assertCheckpoint(otherTopic, otherOffset);
            var independent = received.poll(20, TimeUnit.SECONDS);
            assertThat(independent).isNotNull();
            assertThat(independent.notificationId()).isNotEqualTo(opened.notificationId());
            assertThat(states.findAll()).extracting(row -> row.getTopic()).containsExactlyInAnyOrder(paid, rejected);
            assertThat(notifications.findAll()).hasSize(2).allSatisfy(row -> {
                assertThat(row.getRecipientMemberId()).isEqualTo(7L);
                assertThat(row.getSourceType()).isEqualTo("DLT_ALERT");
            }).extracting(row -> row.getId().toString())
                .containsExactlyInAnyOrder(opened.notificationId(), independent.notificationId());
            assertThat(received).isEmpty();
        } finally {
            recipientsUnavailable.set(false);
            push.unregister(7, stream);
        }
    }

    private long send(TopicPartition partition) throws Exception {
        return kafka.send(partition.topic(), partition.partition(), "synthetic-key", "synthetic-body")
            .get(10, TimeUnit.SECONDS).getRecordMetadata().offset();
    }

    private void awaitAcknowledged(Admin admin, TopicPartition partition, long offset) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
            assertThat(committedOffset(admin, partition)).isEqualTo(offset + 1));
    }

    private Long committedOffset(Admin admin, TopicPartition partition) throws Exception {
        var offsets = admin.listConsumerGroupOffsets(topicNames.consumerGroup("dlt-alerts"))
            .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS);
        var value = offsets.get(partition);
        return value == null ? null : value.offset();
    }

    private void assertCheckpoint(TopicPartition partition, long offset) {
        assertThat(checkpoints.findByTopicAndPartitionNumber(partition.topic(), partition.partition()))
            .hasValueSatisfying(row -> assertThat(row.getWatermark()).isEqualTo(offset));
    }
}
