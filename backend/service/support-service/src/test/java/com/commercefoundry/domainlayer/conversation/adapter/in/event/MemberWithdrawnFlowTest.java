package com.commercefoundry.domainlayer.conversation.adapter.in.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.consume.ProcessedEventStore;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.EventEnvelopeException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * 고객 탈퇴 이벤트 → 열린 상담 종료의 끝에서 끝 흐름(#1932) — 내장 Kafka · H2 라 Docker 없이 돈다. 테스트마다 다른 회원 아이디를 쓴다. 잠금 경합은
 * {@code MemberWithdrawnConversationClosePostgresTest} 가 본다. 계약 위반이 재시도로 분류되지 않았는지는 DLT 헤더의 원인 예외 종류로 본다.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:support-member-withdrawn;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS support",
    "commerce.messaging.enabled=true",
    "commerce.messaging.namespace=commerce-foundry.test",
    "commerce.messaging.retry.attempts=2",
    "commerce.messaging.retry.initial-backoff=200ms",
    "support.member-withdrawn.consumer.enabled=true"
})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EmbeddedKafka(
    partitions = 1,
    bootstrapServersProperty = "spring.kafka.bootstrap-servers",
    topics = {
        MemberWithdrawnFlowTest.TOPIC, MemberWithdrawnFlowTest.TOPIC + ".dlt",
        // 아래는 공용 required-topics 기동 확인용이다
        "commerce-foundry.test.support.conversation-handoff-requested", "commerce-foundry.test.support.conversation-handoff-requested.dlt"
    },
    brokerProperties = {"offsets.topic.num.partitions=1", "offsets.topic.replication.factor=1", "group.initial.rebalance.delay.ms=0"}
)
class MemberWithdrawnFlowTest {

    static final String TOPIC = "commerce-foundry.test.auth.member-withdrawn";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    /** 실제 아이디처럼 길게 둔다 — 짧은 숫자는 로그의 다른 숫자와 우연히 겹친다. */
    private static final AtomicLong MEMBERS = new AtomicLong(1_840_000_000_000_000_000L);

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ConversationWebUseCase web;

    @Autowired
    private ConversationRepository conversations;

    @Autowired
    private ConversationEventRepository events;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private EventEnvelopeCodec codec;

    @Autowired
    private DeadLetters deadLetters;

    @MockitoSpyBean
    private ConversationRepositoryPort conversationPort;

    @MockitoSpyBean
    private ConversationEventRepositoryPort eventPort;

    @MockitoSpyBean
    private ConversationEventPublishPort publisher;

    @BeforeEach
    void setUp() {
        clearInvocations(conversationPort, eventPort, publisher);
    }

    @Test
    @DisplayName("탈퇴한 회원의 열린 상담만 닫고 연결을 끊는다. 다시 온 이벤트 · 상담 없는 회원도 성공이고 끊기는 매번 보낸다. 처리 기록 저장소는 필요 없다")
    void closesTheMembersConversationAndToleratesRedelivery() {
        assertThat(context.getBeansOfType(ProcessedEventStore.class)).isEmpty();
        long member = member();
        long target = open(member);
        long other = open(member());
        EventEnvelope envelope = envelope(member);
        long withoutConversation = member();
        EventEnvelope marker = envelope(withoutConversation);

        send(envelope);
        send(envelope);
        // 파티션 하나 · 컨슈머 하나라 뒤 이벤트가 처리되면 앞의 중복도 끝났다
        send(marker);
        awaitDisconnected(withoutConversation, 1);

        assertThat(conversation(target).getStatus()).isEqualTo(ConversationStatus.CLOSED);
        assertThat(conversation(target).getOpenMemberId()).isNull();
        assertThat(history(target)).singleElement().satisfies(event -> {
            assertThat(event.getActorType()).isEqualTo(ConversationActorType.SYSTEM);
            assertThat(event.getToStatus()).isEqualTo(ConversationStatus.CLOSED);
        });
        assertThat(conversation(other).getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(history(other)).isEmpty();
        verify(publisher, times(1)).publish(ConversationStreamEvent.statusChanged(target, ConversationStatus.CLOSED, 0));
        verify(publisher, times(2)).disconnectMember(member);
        assertThat(deadLetters.causes).doesNotContainKeys(envelope.eventId().toString(), marker.eventId().toString());
    }

    @Test
    @DisplayName("계약과 다른 이벤트는 재시도 없이 DLT 로 가고 상담 · 연결은 그대로다 — 로그에 회원 아이디가 없다")
    void contractViolationsGoToDeadLetter(CapturedOutput output) {
        long member = member();
        long conversation = open(member);
        String id = Long.toString(member);
        String otherId = Long.toString(member());
        EventEnvelope wrongType = envelope("member-created", 1, "auth", "member", id, payload(id));
        EventEnvelope wrongProducer = envelope("member-withdrawn", 1, "order", "member", id, payload(id));
        EventEnvelope wrongAggregateType = envelope("member-withdrawn", 1, "auth", "order", id, payload(id));
        EventEnvelope wrongAggregateId = envelope("member-withdrawn", 1, "auth", "member", otherId, payload(id));
        EventEnvelope wrongKey = envelope(member);
        EventEnvelope malformedId = envelope("member-withdrawn", 1, "auth", "member", "abc", payload("abc"));
        EventEnvelope noWithdrawnAt = envelope("member-withdrawn", 1, "auth", "member", id, codec.toTree(Map.of("memberId", id)));
        EventEnvelope nullPayload = envelope("member-withdrawn", 1, "auth", "member", id, JsonNodeFactory.instance.nullNode());
        EventEnvelope newerVersion = envelope("member-withdrawn", 2, "auth", "member", id, payload(id));

        Map<EventEnvelope, String> keys = new HashMap<>(Map.of(wrongKey, otherId, wrongAggregateId, id));
        var violations = List.of(wrongType, wrongProducer, wrongAggregateType, wrongAggregateId, wrongKey, malformedId, noWithdrawnAt, nullPayload);
        violations.forEach(violation -> send(keys.getOrDefault(violation, violation.aggregateId()), violation));
        send(id, newerVersion);
        kafkaTemplate.send(TOPIC, id, "null");

        for (EventEnvelope violation : violations) {
            assertThat(awaitDeadLetter(violation.eventId().toString())).isEqualTo(NonRetryableEventException.class.getName());
        }
        assertThat(awaitDeadLetter(newerVersion.eventId().toString())).isEqualTo(EventEnvelopeException.class.getName());
        assertThat(awaitDeadLetter(DeadLetters.NULL_BODY)).isEqualTo(NonRetryableEventException.class.getName());
        verify(conversationPort, never()).findOpenByMemberIdForUpdate(anyLong());
        verify(publisher, never()).disconnectMember(anyLong());
        assertThat(conversation(conversation).getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(output.getAll()).doesNotContain(id, otherId);
    }

    @Test
    @DisplayName("전이 기록에서 실패하면 상태까지 롤백되고 신호를 보내지 않으며, 재시도가 성공하면 한 번 닫힌다")
    void retryAfterRollbackSucceeds() {
        long member = member();
        long conversation = open(member);
        EventEnvelope envelope = envelope(member);
        AtomicBoolean failed = new AtomicBoolean();
        AtomicReference<ConversationStatus> afterRollback = new AtomicReference<>();
        doAnswer(invocation -> {
            if (failed.compareAndSet(false, true)) {
                throw new QueryTimeoutException("상태를 바꾼 뒤 실패");
            }
            return invocation.callRealMethod();
        }).when(eventPort).append(anyLong(), any());
        doAnswer(invocation -> {
            if (failed.get()) {
                // 재시도가 잠그기 전에 첫 시도가 남긴 것을 본다
                afterRollback.set(conversation(conversation).getStatus());
                verify(publisher, never()).disconnectMember(member);
            }
            return invocation.callRealMethod();
        }).when(conversationPort).findOpenByMemberIdForUpdate(member);

        send(envelope);

        awaitDisconnected(member, 1);
        assertThat(afterRollback.get()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(conversation(conversation).getStatus()).isEqualTo(ConversationStatus.CLOSED);
        assertThat(history(conversation)).hasSize(1);
        verify(publisher, times(1)).publish(any());
        assertThat(deadLetters.causes).doesNotContainKey(envelope.eventId().toString());
        reset(eventPort, conversationPort);
    }

    @Test
    @DisplayName("연결 신호가 모두 실패해도 종료는 남고 다시 시도하지 않는다")
    void signalFailureDoesNotRetryTheEvent() {
        long member = member();
        long conversation = open(member);
        EventEnvelope envelope = envelope(member);
        doThrow(new IllegalStateException("synthetic")).when(publisher).publish(any());
        doThrow(new IllegalStateException("synthetic")).when(publisher).disconnectMember(member);
        long markerMember = member();

        send(envelope);
        send(envelope(markerMember));
        awaitDisconnected(markerMember, 1);

        assertThat(conversation(conversation).getStatus()).isEqualTo(ConversationStatus.CLOSED);
        verify(publisher, times(1)).publish(any());
        verify(publisher, times(1)).disconnectMember(member);
        assertThat(deadLetters.causes).doesNotContainKey(envelope.eventId().toString());
        reset(publisher);
    }

    private static long member() {
        return MEMBERS.incrementAndGet();
    }

    private long open(long memberId) {
        return Long.parseLong(web.open(memberId, null, new ConversationOpenCommand(ConversationLocale.KO)).id());
    }

    private ConversationEntity conversation(long id) {
        return conversations.findById(id).orElseThrow();
    }

    private List<ConversationEventEntity> history(long id) {
        return events.findByConversationIdOrderByIdAsc(id);
    }

    private JsonNode payload(String memberId) {
        return codec.toTree(Map.of("memberId", memberId, "withdrawnAt", "2026-12-01T04:00:00Z"));
    }

    private EventEnvelope envelope(long memberId) {
        String id = Long.toString(memberId);
        return envelope("member-withdrawn", 1, "auth", "member", id, payload(id));
    }

    private static EventEnvelope envelope(String eventType, int version, String producer, String aggregateType, String aggregateId, JsonNode payload) {
        return new EventEnvelope(UUID.randomUUID(), eventType, version, Instant.now(), producer, aggregateType, aggregateId, payload);
    }

    private void send(EventEnvelope envelope) {
        send(envelope.aggregateId(), envelope);
    }

    private void send(String key, EventEnvelope envelope) {
        kafkaTemplate.send(TOPIC, key, codec.encode(envelope));
    }

    private void awaitDisconnected(long memberId, int times) {
        await().atMost(TIMEOUT).untilAsserted(() -> verify(publisher, times(times)).disconnectMember(memberId));
    }

    /** @return 원인 예외 클래스 이름 */
    private String awaitDeadLetter(String event) {
        return await().atMost(TIMEOUT).until(() -> deadLetters.causes.get(event), cause -> cause != null);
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

        private static final String NULL_BODY = "null";

        private final EventEnvelopeCodec codec;
        private final Map<String, String> causes = new ConcurrentHashMap<>();

        DeadLetters(EventEnvelopeCodec codec) {
            this.codec = codec;
        }

        @KafkaListener(topics = TOPIC + ".dlt", groupId = "commerce-foundry.test.support.member-withdrawn-dlt-probe")
        void on(ConsumerRecord<String, String> record) {
            byte[] cause = record.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN).value();
            EventEnvelope envelope = codec.decode(record.value());
            causes.put(envelope == null ? NULL_BODY : envelope.eventId().toString(), new String(cause, StandardCharsets.UTF_8));
        }
    }
}
