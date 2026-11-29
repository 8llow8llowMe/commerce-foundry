package com.commercefoundry.domainlayer.campaign.adapter.in.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingTriggerCommand;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingTriggerUseCase;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 마케팅 트리거 이벤트 계약 v1 (#230 PR-C1). */
class MarketingTriggerEventListenerTest {

    private final EventEnvelopeCodec codec = new EventEnvelopeCodec(65536);
    private final MarketingTriggerUseCase useCase = mock(MarketingTriggerUseCase.class);
    private final MarketingTriggerEventListener listener = new MarketingTriggerEventListener(useCase, codec);

    @Test
    @DisplayName("v1 계약 — 시나리오 · 회원 아이디(문자열) · 대상 키로 예약을 요청한다")
    void acceptsV1Contract() {
        listener.onTrigger(value(1, "RESTOCK", "7", "sku:42"));
        verify(useCase).receive(new MarketingTriggerCommand(MarketingScenario.RESTOCK, 7L, "sku:42"));
    }

    @ParameterizedTest
    @CsvSource({
        "UNKNOWN_SCENARIO, 7, sku:42",
        "RESTOCK, 0, sku:42",
        "RESTOCK, PRIVATE_SENTINEL, sku:42",
        "RESTOCK, 7, PRIVATE_SENTINEL@example.com"
    })
    @DisplayName("모르는 시나리오 · 아이디 · 대상 키 형식 오류는 바로 DLT 이고, 예외 메시지에 값을 싣지 않는다")
    void rejectsInvalidContractWithoutLeakingValues(String scenario, String memberId, String subjectKey) {
        assertThatThrownBy(() -> listener.onTrigger(value(1, scenario, memberId, subjectKey)))
            .isInstanceOf(NonRetryableEventException.class).hasMessageNotContaining("PRIVATE_SENTINEL").hasNoCause();
        verifyNoInteractions(useCase);
    }

    @Test
    @DisplayName("모르는 새 버전 · 페이로드 null 은 바로 DLT 다")
    void rejectsUnknownVersionAndNullPayload() {
        assertThatThrownBy(() -> listener.onTrigger(value(2, "RESTOCK", "7", "sku:42"))).isInstanceOf(RuntimeException.class);
        String nullPayload = codec.encode(new EventEnvelope(UUID.randomUUID(), "marketing-trigger", 1, Instant.now(), "product", "member", "7",
            tools.jackson.databind.node.NullNode.getInstance()));
        assertThatThrownBy(() -> listener.onTrigger(nullPayload)).isInstanceOf(RuntimeException.class);
        verifyNoInteractions(useCase);
        assertThat(MarketingTriggerEventListener.CONSUMER_PURPOSE).isEqualTo("marketing-trigger");
    }

    private String value(int version, String scenario, String memberId, String subjectKey) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("scenario", scenario);
        payload.put("memberId", memberId);
        payload.put("subjectKey", subjectKey);
        payload.put("occurredAt", "2026-11-29T03:00:00Z");
        return codec.encode(new EventEnvelope(UUID.randomUUID(), "marketing-trigger", version, Instant.now(), "product", "member", memberId,
            codec.toTree(payload)));
    }
}
