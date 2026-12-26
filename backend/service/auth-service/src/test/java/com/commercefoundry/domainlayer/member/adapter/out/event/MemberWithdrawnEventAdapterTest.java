package com.commercefoundry.domainlayer.member.adapter.out.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.messaging.MessagingException;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.outbox.OutboxRow;
import com.commercefoundry.messaging.publish.EventPublisher;
import com.commercefoundry.messaging.support.InMemoryOutboxStore;
import com.commercefoundry.messaging.support.NoOpTransactionManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 고객 탈퇴 이벤트 (#884) — 실제 발행기 · 코덱(금지 필드 검사 포함)으로 outbox 행을 본다. */
class MemberWithdrawnEventAdapterTest {

    private static final long MEMBER_ID = 4_611_686_018_427_387_904L;
    private static final Instant NOW = Instant.parse("2026-12-26T03:00:01Z");
    private static final Instant WITHDRAWN_AT = Instant.parse("2026-12-26T03:00:00.123456Z");

    private final InMemoryOutboxStore outbox = new InMemoryOutboxStore();
    private final MemberWithdrawnEventAdapter adapter = new MemberWithdrawnEventAdapter(
        new EventPublisher(() -> outbox, new EventEnvelopeCodec(65_536), "auth", Clock.fixed(NOW, ZoneOffset.UTC)));

    @Test
    @DisplayName("member-withdrawn v1 한 건 — 키는 회원 아이디, 페이로드는 회원 아이디(문자열) · 탈퇴 시각 두 칸뿐이다")
    void publishesIdAndTimeOnly() {
        new TransactionTemplate(new NoOpTransactionManager()).executeWithoutResult(status -> adapter.withdrawn(MEMBER_ID, WITHDRAWN_AT));

        assertThat(outbox.rows()).hasSize(1);
        OutboxRow row = outbox.rows().getFirst();
        assertThat(row.aggregateType()).isEqualTo("member");
        assertThat(row.aggregateId()).isEqualTo("4611686018427387904");
        assertThat(row.eventType()).isEqualTo("member-withdrawn");
        assertThat(row.schemaVersion()).isEqualTo(1);
        assertThat(row.availableAt()).isEqualTo(NOW);
        JsonNode payload = JsonMapper.builder().build().readTree(row.envelopeJson()).path("payload");
        assertThat(payload.propertyNames()).containsExactlyInAnyOrder("memberId", "withdrawnAt");
        assertThat(payload.path("memberId").asString()).isEqualTo("4611686018427387904");
        assertThat(payload.path("withdrawnAt").asString()).isEqualTo("2026-12-26T03:00:00.123456Z");
    }

    @Test
    @DisplayName("쓰기 트랜잭션 밖에서 부르면 거절하고 행을 남기지 않는다")
    void requiresTransaction() {
        assertThatThrownBy(() -> adapter.withdrawn(MEMBER_ID, WITHDRAWN_AT)).isInstanceOf(MessagingException.class);
        assertThat(outbox.rows()).isEmpty();
    }
}
