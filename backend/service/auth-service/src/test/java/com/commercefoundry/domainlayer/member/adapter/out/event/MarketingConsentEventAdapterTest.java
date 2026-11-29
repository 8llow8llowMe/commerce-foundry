package com.commercefoundry.domainlayer.member.adapter.out.event;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.member.domain.model.AgreementType;
import com.commercefoundry.domainlayer.member.domain.model.MarketingConsentSource;
import com.commercefoundry.domainlayer.member.domain.model.MemberAgreement;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.outbox.OutboxRow;
import com.commercefoundry.messaging.publish.EventPublisher;
import com.commercefoundry.messaging.support.InMemoryOutboxStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 광고성 정보 수신 동의 · 철회 이벤트 (#230 C3a) — 실제 발행기 · 코덱(금지 필드 검사 포함)으로 outbox 행을 본다. */
class MarketingConsentEventAdapterTest {

    private static final Instant NOW = Instant.parse("2026-11-29T03:00:00Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final InMemoryOutboxStore outbox = new InMemoryOutboxStore();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final MarketingConsentEventAdapter adapter = new MarketingConsentEventAdapter(
        new EventPublisher(() -> outbox, new EventEnvelopeCodec(65_536), "auth", clock), clock);
    /** 발행기는 실제 쓰기 트랜잭션 안에서만 쓴다 — 커밋 뒤에 행이 보이는 것까지 같은 경계로 돌린다. */
    private final TransactionTemplate tx = new TransactionTemplate(new NoOpTransactionManager());

    @Test
    @DisplayName("발행은 쓰기 트랜잭션 안에서만 — 밖에서 부르면 거절한다(업무 트랜잭션과 같은 커밋)")
    void requiresTransaction() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> adapter.changed(
                List.of(new MemberAgreement(3L, 7L, AgreementType.MARKETING, true, "marketing-v2")), MarketingConsentSource.SIGN_UP))
            .isInstanceOf(com.commercefoundry.messaging.MessagingException.class);
        assertThat(outbox.rows()).isEmpty();
    }

    @Test
    @DisplayName("마케팅 · 야간 행마다 한 건, 키는 회원 아이디 — 이용약관 · 개인정보 행은 거른다")
    void onlyMarketingRowsArePublishedKeyedByMember() {
        changed(List.of(
            new MemberAgreement(1L, 7L, AgreementType.TERMS_OF_SERVICE, true, "tos"),
            new MemberAgreement(2L, 7L, AgreementType.PRIVACY_POLICY, true, "privacy"),
            new MemberAgreement(3L, 7L, AgreementType.MARKETING, false, "marketing-v2"),
            new MemberAgreement(4L, 7L, AgreementType.MARKETING_NIGHT, false, "marketing-v2")), MarketingConsentSource.CONSENT_SETTINGS);

        List<OutboxRow> rows = outbox.rows();
        assertThat(rows).hasSize(2).allSatisfy(row -> {
            assertThat(row.aggregateType()).isEqualTo("member");
            assertThat(row.aggregateId()).isEqualTo("7");
            assertThat(row.eventType()).isEqualTo("marketing-consent-changed");
            assertThat(row.schemaVersion()).isEqualTo(1);
            assertThat(row.availableAt()).isEqualTo(NOW);
        });
        JsonNode first = JSON.readTree(rows.get(0).envelopeJson()).path("payload");
        assertThat(first.path("memberId").asString()).isEqualTo("7");
        assertThat(first.path("agreementId").asString()).isEqualTo("3");
        assertThat(first.path("type").asString()).isEqualTo("MARKETING");
        assertThat(first.path("agreed").asBoolean()).isFalse();
        assertThat(first.path("termsVersion").asString()).isEqualTo("marketing-v2");
        assertThat(first.path("source").asString()).isEqualTo("CONSENT_SETTINGS");
        assertThat(first.path("processedAt").asString()).isEqualTo("2026-11-29T03:00:00Z");
        assertThat(JSON.readTree(rows.get(1).envelopeJson()).path("payload").path("type").asString()).isEqualTo("MARKETING_NIGHT");
    }

    @Test
    @DisplayName("페이로드에는 아이디 · 코드 · 시각만 — 이메일 · 이름 · 전화 칸이 없다")
    void payloadCarriesNoContactFields() {
        changed(List.of(new MemberAgreement(3L, 7L, AgreementType.MARKETING, true, "marketing-v2")), MarketingConsentSource.SIGN_UP);

        JsonNode payload = JSON.readTree(outbox.rows().getFirst().envelopeJson()).path("payload");
        assertThat(payload.propertyNames()).containsExactlyInAnyOrder("memberId", "agreementId", "type", "agreed", "termsVersion", "source", "processedAt");
        assertThat(outbox.rows().getFirst().envelopeJson()).doesNotContain("@", "email", "phone", "name\"");
    }

    @Test
    @DisplayName("마케팅 행이 없으면 아무것도 남기지 않는다")
    void nothingWithoutMarketingRows() {
        changed(List.of(new MemberAgreement(1L, 7L, AgreementType.TERMS_OF_SERVICE, true, "tos")), MarketingConsentSource.SIGN_UP);
        changed(List.of(), MarketingConsentSource.PROFILE);

        assertThat(outbox.rows()).isEmpty();
    }

    private void changed(List<MemberAgreement> rows, MarketingConsentSource source) {
        tx.executeWithoutResult(status -> adapter.changed(rows, source));
    }

    /** 자원 없이 트랜잭션 경계(실제 트랜잭션 표시 · 동기화 · 커밋 콜백)만 만드는 관리자. */
    private static final class NoOpTransactionManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
