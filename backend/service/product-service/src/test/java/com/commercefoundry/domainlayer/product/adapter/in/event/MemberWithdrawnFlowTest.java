package com.commercefoundry.domainlayer.product.adapter.in.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.RestockAlertSubscriptionEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.RestockAlertSubscriptionRepository;
import com.commercefoundry.domainlayer.product.application.port.out.RestockAlertSubscriptionRepositoryPort;
import com.commercefoundry.global.messaging.ProcessedEventRepository;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.EventEnvelopeException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * 고객 탈퇴 이벤트 → 재입고 알림 신청 삭제의 끝에서 끝 흐름(#1927) — 내장 Kafka · H2 라 Docker 없이 돈다. 테스트마다 다른 회원 아이디를 쓴다.
 * 계약 위반이 재시도로 분류되지 않았는지는 DLT 헤더의 원인 예외 종류로 본다.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:product-member-withdrawn;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS product",
    "commerce.messaging.enabled=true",
    "commerce.messaging.namespace=commerce-foundry.test",
    "commerce.messaging.retry.attempts=2",
    "commerce.messaging.retry.initial-backoff=200ms",
    "product.member-withdrawn.consumer.enabled=true"
})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EmbeddedKafka(
    partitions = 1,
    bootstrapServersProperty = "spring.kafka.bootstrap-servers",
    topics = {
        MemberWithdrawnFlowTest.TOPIC, MemberWithdrawnFlowTest.TOPIC + ".dlt",
        // 아래는 공용 required-topics 기동 확인용이다
        "commerce-foundry.test.order.order-expired", "commerce-foundry.test.order.order-expired.dlt",
        "commerce-foundry.test.order.order-canceled", "commerce-foundry.test.order.order-canceled.dlt",
        "commerce-foundry.test.product.marketing-trigger", "commerce-foundry.test.product.marketing-trigger.dlt"
    },
    brokerProperties = {"offsets.topic.num.partitions=1", "offsets.topic.replication.factor=1", "group.initial.rebalance.delay.ms=0"}
)
class MemberWithdrawnFlowTest {

    static final String TOPIC = "commerce-foundry.test.auth.member-withdrawn";
    private static final String GROUP = "commerce-foundry.test.product.member-withdrawn";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final AtomicLong IDS = new AtomicLong(800_000L);

    @Autowired
    private RestockAlertSubscriptionRepository subscriptions;

    @Autowired
    private ProcessedEventRepository processedEvents;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private EventEnvelopeCodec codec;

    @Autowired
    private DeadLetters deadLetters;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoSpyBean
    private RestockAlertSubscriptionRepositoryPort subscriptionPort;

    @BeforeEach
    void setUp() {
        clearInvocations(subscriptionPort);
    }

    @Test
    @DisplayName("탈퇴한 회원의 신청만 모두 지우고 다른 회원의 신청은 그대로 둔다. 같은 이벤트가 다시 와도 한 번만 처리한다")
    void deletesOnlyTheMembersSubscriptionsOnce() {
        long member = member(2);
        long other = member(1);
        EventEnvelope envelope = envelope(member);

        send(envelope);
        send(envelope);
        // 파티션 하나 · 컨슈머 하나라 뒤 이벤트가 처리되면 앞의 중복도 끝났다. 신청이 없는 회원도 정상 처리다
        long withoutSubscription = member(0);
        EventEnvelope marker = envelope(withoutSubscription);
        send(marker);
        awaitProcessed(marker);

        assertThat(subscriptionCount(member)).isZero();
        assertThat(subscriptionCount(other)).isEqualTo(1);
        assertThat(processedRows(envelope)).isEqualTo(1);
        verify(subscriptionPort, times(1)).deleteAllByMember(member);
        verify(subscriptionPort, never()).deleteAllByMember(other);
        assertThat(deadLetters.causes).doesNotContainKeys(envelope.eventId(), marker.eventId());
    }

    @Test
    @DisplayName("계약과 다른 이벤트는 재시도 없이 DLT 로 가고 신청 · 처리 기록은 그대로다")
    void contractViolationsGoToDeadLetter() {
        long member = member(1);
        long other = member(1);
        String id = Long.toString(member);
        String otherId = Long.toString(other);
        EventEnvelope wrongType = envelope("member-created", 1, "auth", "member", id, id);
        EventEnvelope wrongProducer = envelope("member-withdrawn", 1, "order", "member", id, id);
        EventEnvelope wrongAggregateType = envelope("member-withdrawn", 1, "auth", "order", id, id);
        EventEnvelope wrongAggregateId = envelope("member-withdrawn", 1, "auth", "member", otherId, id);
        EventEnvelope wrongKey = envelope("member-withdrawn", 1, "auth", "member", id, id);
        EventEnvelope malformedId = envelope("member-withdrawn", 1, "auth", "member", "abc", "abc");
        EventEnvelope newerVersion = envelope("member-withdrawn", 2, "auth", "member", id, id);
        EventEnvelope nullPayload = new EventEnvelope(UUID.randomUUID(), "member-withdrawn", 1, Instant.now(), "auth", "member", id, JsonNodeFactory.instance.nullNode());

        send(id, wrongType);
        send(id, wrongProducer);
        send(id, wrongAggregateType);
        send(id, wrongAggregateId);
        send(otherId, wrongKey);
        send("abc", malformedId);
        send(id, newerVersion);
        send(id, nullPayload);

        for (EventEnvelope violation : List.of(wrongType, wrongProducer, wrongAggregateType, wrongAggregateId, wrongKey, malformedId, nullPayload)) {
            assertThat(awaitDeadLetter(violation)).isEqualTo(NonRetryableEventException.class.getName());
            assertThat(processedRows(violation)).isZero();
        }
        assertThat(awaitDeadLetter(newerVersion)).isEqualTo(EventEnvelopeException.class.getName());
        assertThat(processedRows(newerVersion)).isZero();
        verify(subscriptionPort, never()).deleteAllByMember(anyLong());
        assertThat(subscriptionCount(member)).isEqualTo(1);
        assertThat(subscriptionCount(other)).isEqualTo(1);
    }

    @Test
    @DisplayName("삭제 뒤 실패하면 삭제와 처리 기록이 함께 롤백되고, 재시도가 성공하면 신청이 지워지고 기록은 한 행이다")
    void retryAfterRollbackSucceeds() {
        long member = member(2);
        EventEnvelope envelope = envelope(member);
        AtomicBoolean failed = new AtomicBoolean();
        AtomicReference<List<Long>> afterRollback = new AtomicReference<>();
        doAnswer(invocation -> {
            if (failed.compareAndSet(false, true)) {
                invocation.callRealMethod();
                throw new QueryTimeoutException("삭제 뒤 실패");
            }
            // 두 번째 시도의 트랜잭션 밖(새 연결)에서 첫 시도가 남긴 것을 본다
            afterRollback.set(inNewTransaction(() -> List.of(subscriptionCount(member), processedRows(envelope))));
            return invocation.callRealMethod();
        }).when(subscriptionPort).deleteAllByMember(member);

        send(envelope);

        awaitProcessed(envelope);
        assertThat(afterRollback.get()).containsExactly(2L, 0L);
        assertThat(subscriptionCount(member)).isZero();
        assertThat(processedRows(envelope)).isEqualTo(1);
        assertThat(deadLetters.causes).doesNotContainKey(envelope.eventId());
    }

    @Test
    @DisplayName("재시도도 실패하면 DLT 로 가고 신청은 남으며 처리 기록은 없다")
    void exhaustedRetriesGoToDeadLetter() {
        long member = member(1);
        EventEnvelope envelope = envelope(member);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new QueryTimeoutException("삭제 뒤 실패");
        }).when(subscriptionPort).deleteAllByMember(member);

        send(envelope);

        assertThat(awaitDeadLetter(envelope)).isEqualTo(QueryTimeoutException.class.getName());
        verify(subscriptionPort, times(2)).deleteAllByMember(member);
        assertThat(subscriptionCount(member)).isEqualTo(1);
        assertThat(processedRows(envelope)).isZero();
    }

    private long member(int subscriptionCount) {
        long memberId = IDS.incrementAndGet();
        for (int index = 0; index < subscriptionCount; index++) {
            subscriptions.save(RestockAlertSubscriptionEntity.builder().id(IDS.incrementAndGet()).memberId(memberId).skuId(IDS.incrementAndGet()).build());
        }
        return memberId;
    }

    private EventEnvelope envelope(long memberId) {
        String id = Long.toString(memberId);
        return envelope("member-withdrawn", 1, "auth", "member", id, id);
    }

    private EventEnvelope envelope(String eventType, int version, String producer, String aggregateType, String aggregateId, String memberId) {
        return new EventEnvelope(UUID.randomUUID(), eventType, version, Instant.now(), producer, aggregateType, aggregateId,
            codec.toTree(Map.of("memberId", memberId, "withdrawnAt", "2026-12-01T04:00:00Z")));
    }

    private void send(EventEnvelope envelope) {
        send(envelope.aggregateId(), envelope);
    }

    private void send(String key, EventEnvelope envelope) {
        kafkaTemplate.send(TOPIC, key, codec.encode(envelope));
    }

    private void awaitProcessed(EventEnvelope envelope) {
        await().atMost(TIMEOUT).until(() -> processedEvents.existsByConsumerGroupAndEventId(GROUP, envelope.eventId()));
    }

    /** @return 원인 예외 클래스 이름 */
    private String awaitDeadLetter(EventEnvelope envelope) {
        return await().atMost(TIMEOUT).until(() -> deadLetters.causes.get(envelope.eventId()), cause -> cause != null);
    }

    private long processedRows(EventEnvelope envelope) {
        return processedEvents.findAll().stream().filter(row -> row.getEventId().equals(envelope.eventId())).count();
    }

    private long subscriptionCount(long memberId) {
        return subscriptions.findAll().stream().filter(row -> row.getMemberId().equals(memberId)).count();
    }

    private <T> T inNewTransaction(Supplier<T> query) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return transaction.execute(status -> query.get());
    }

    @TestConfiguration
    static class DeadLetterProbe {

        @Bean
        DeadLetters memberWithdrawnDeadLetters(EventEnvelopeCodec codec) {
            return new DeadLetters(codec);
        }
    }

    /** DLT 를 읽어 이벤트별 원인 예외 종류를 모은다 — 그룹도 이 환경 namespace 로 시작해야 공통 리스너 검사를 통과한다. */
    static class DeadLetters {

        private final EventEnvelopeCodec codec;
        private final Map<UUID, String> causes = new ConcurrentHashMap<>();

        DeadLetters(EventEnvelopeCodec codec) {
            this.codec = codec;
        }

        @KafkaListener(topics = TOPIC + ".dlt", groupId = "commerce-foundry.test.product.member-withdrawn-dlt-probe")
        void on(ConsumerRecord<String, String> record) {
            byte[] cause = record.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN).value();
            causes.put(codec.decode(record.value()).eventId(), new String(cause, StandardCharsets.UTF_8));
        }
    }
}
