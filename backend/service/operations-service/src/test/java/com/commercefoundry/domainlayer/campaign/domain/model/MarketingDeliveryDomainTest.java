package com.commercefoundry.domainlayer.campaign.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 마케팅 발송 예약 도메인 — 야간 창 · 상태 전이 · 대상 키 (#230 PR-C1). */
class MarketingDeliveryDomainTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final QuietHours NIGHT = new QuietHours(SEOUL, LocalTime.of(21, 0), LocalTime.of(8, 0));
    private static final Instant NOW = Instant.parse("2026-11-29T03:00:00Z");

    @ParameterizedTest
    @CsvSource({
        // 서울 시각 기준 — 시작 포함 · 끝 제외
        "2026-11-29T20:59:59+09:00, false",
        "2026-11-29T21:00:00+09:00, true",
        "2026-11-30T02:00:00+09:00, true",
        "2026-11-30T07:59:59+09:00, true",
        "2026-11-30T08:00:00+09:00, false",
        "2026-11-30T12:00:00+09:00, false"
    })
    @DisplayName("야간 창 21:00~08:00 은 시작을 포함하고 끝을 뺀다 — 설정한 시간대로 판정한다")
    void quietHoursBoundaries(String at, boolean quiet) {
        assertThat(NIGHT.contains(java.time.OffsetDateTime.parse(at).toInstant())).isEqualTo(quiet);
    }

    @Test
    @DisplayName("창 안이면 창이 끝나는 다음 시각으로 미루고(자정 전 → 다음 날 08:00, 자정 뒤 → 그날 08:00), 창 밖이면 그대로다")
    void nextAllowed() {
        assertThat(NIGHT.nextAllowed(Instant.parse("2026-11-29T13:30:00Z"))) // 22:30 KST
            .isEqualTo(Instant.parse("2026-11-29T23:00:00Z")); // 다음 날 08:00 KST
        assertThat(NIGHT.nextAllowed(Instant.parse("2026-11-29T18:00:00Z"))) // 03:00 KST
            .isEqualTo(Instant.parse("2026-11-29T23:00:00Z"));
        assertThat(NIGHT.nextAllowed(NOW)).isEqualTo(NOW); // 12:00 KST
        // 다른 시간대 설정이면 그 시간대로 판정한다 — 매장 시간대를 코드에 박지 않는다
        assertThat(new QuietHours(ZoneId.of("UTC"), LocalTime.of(21, 0), LocalTime.of(8, 0)).contains(Instant.parse("2026-11-29T13:30:00Z"))).isFalse();
        var lunch = new QuietHours(SEOUL, LocalTime.of(12, 0), LocalTime.of(13, 0));
        assertThat(lunch.nextAllowed(NOW.plusSeconds(1800))).isEqualTo(Instant.parse("2026-11-29T04:00:00Z"));
        assertThatThrownBy(() -> new QuietHours(SEOUL, LocalTime.NOON, LocalTime.NOON)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("예약은 끝 상태 하나로 한 번만 간다 — 스텁 수락 · 동의 없음 멈춤, 끝난 예약은 다시 바꾸지 않는다")
    void transitions() {
        MarketingDelivery scheduled = MarketingDelivery.schedule(1L, MarketingScenario.RESTOCK, 7L, "sku:42", NOW, null);
        assertThat(scheduled.status()).isEqualTo(MarketingDeliveryStatus.SCHEDULED);
        assertThat(scheduled.finishedAt()).isNull();

        MarketingDelivery accepted = scheduled.beginChannelAttempt(NOW).recordChannelResult(MarketingChannelResult.STUB_ACCEPTED, NOW.plusSeconds(5));
        assertThat(accepted.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED);
        assertThat(accepted.finishedAt()).isEqualTo(NOW.plusSeconds(5));
        assertThatThrownBy(() -> accepted.skipWithoutConsent(NOW)).isInstanceOf(IllegalStateException.class);

        MarketingDelivery skipped = scheduled.skipWithoutConsent(NOW);
        assertThat(skipped.status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_NO_CONSENT);
        assertThatThrownBy(() -> skipped.beginChannelAttempt(NOW)).isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> new MarketingDelivery(1L, MarketingScenario.RESTOCK, 7L, "sku:42", NOW, MarketingDeliveryStatus.STUB_ACCEPTED, null, 0L, null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("예약할 때 적은 캠페인은 어느 끝 상태로 가도 남는다. 진행 중 캠페인이 없으면 null 이고 0 · 음수는 거절한다 (#230)")
    void campaignIsKeptAcrossTransitions() {
        MarketingDelivery scheduled = MarketingDelivery.schedule(1L, MarketingScenario.ABANDONED_CART, 7L, "cart:1", NOW, 230L);
        assertThat(scheduled.campaignId()).isEqualTo(230L);

        MarketingDelivery attempted = scheduled.beginChannelAttempt(NOW);
        assertThat(attempted.campaignId()).isEqualTo(230L);
        for (MarketingChannelResult result : MarketingChannelResult.values()) {
            assertThat(attempted.recordChannelResult(result, NOW).campaignId()).as(result.name()).isEqualTo(230L);
        }
        assertThat(scheduled.skipWithoutConsent(NOW).campaignId()).isEqualTo(230L);
        assertThat(scheduled.skipInactiveCart(NOW).campaignId()).isEqualTo(230L);

        assertThat(MarketingDelivery.schedule(1L, MarketingScenario.RESTOCK, 7L, "sku:42", NOW, null).campaignId()).isNull();
        assertThatThrownBy(() -> MarketingDelivery.schedule(1L, MarketingScenario.RESTOCK, 7L, "sku:42", NOW, 0L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MarketingDelivery.schedule(1L, MarketingScenario.RESTOCK, 7L, "sku:42", NOW, -1L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("장바구니 이탈 예약만 회차 UUID 를 읽고 장바구니 무효로 멈출 수 있다")
    void abandonedCartGenerationAndInactiveSkip() {
        String generation = "68287c14-05ee-4292-9511-8205782e62ab";
        MarketingDelivery cart = MarketingDelivery.schedule(1L, MarketingScenario.ABANDONED_CART, 7L, "cart:" + generation, NOW, null);
        assertThat(cart.cartGeneration()).isEqualTo(generation);
        MarketingDelivery inactive = cart.skipInactiveCart(NOW);
        assertThat(inactive.status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_CART_INACTIVE);
        assertThat(inactive.finishedAt()).isEqualTo(NOW);
        assertThatThrownBy(() -> inactive.beginChannelAttempt(NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> inactive.skipWithoutConsent(NOW)).isInstanceOf(IllegalStateException.class);

        assertThat(MarketingDelivery.schedule(2L, MarketingScenario.ABANDONED_CART, 7L, "cart:legacy", NOW, null).cartGeneration()).isNull();
        assertThat(MarketingDelivery.schedule(3L, MarketingScenario.ABANDONED_CART, 7L, generation, NOW, null).cartGeneration()).isNull();
        MarketingDelivery restock = MarketingDelivery.schedule(4L, MarketingScenario.RESTOCK, 7L, "cart:" + generation, NOW, null);
        assertThat(restock.cartGeneration()).isNull();
        assertThatThrownBy(() -> restock.skipInactiveCart(NOW)).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"buyer@example.com", "010-0000-0000 ", "홍길동", "", "a b"})
    @DisplayName("대상 키는 아이디 모양만 받는다 — 이메일 · 이름 · 공백이 든 값은 거절한다")
    void subjectKeyRejectsPersonalLookingValues(String subjectKey) {
        assertThat(MarketingDelivery.validSubjectKey(subjectKey)).isFalse();
        assertThatThrownBy(() -> MarketingDelivery.schedule(1L, MarketingScenario.RESTOCK, 7L, subjectKey, NOW, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({
        "STUB_ACCEPTED, true",
        "TEST_ACCEPTED, true",
        "OUTCOME_UNKNOWN, true",
        "SCHEDULED, false",
        "SKIPPED_NO_CONSENT, false",
        "CHANNEL_REJECTED, false",
        "SKIPPED_CART_INACTIVE, false"
    })
    @DisplayName("빈도 제한은 채널 호출을 시작한 예약만 센다 — 미확정은 포함, 거절 · 미발송 종료 · 예약 중은 제외 (#230)")
    void frequencyCapCountsChannelAttemptsOnly(MarketingDeliveryStatus status, boolean counted) {
        assertThat(status.countsTowardFrequencyCap()).isEqualTo(counted);
        assertThat(MarketingDeliveryStatus.frequencyCapCounted().contains(status)).isEqualTo(counted);
    }
}
