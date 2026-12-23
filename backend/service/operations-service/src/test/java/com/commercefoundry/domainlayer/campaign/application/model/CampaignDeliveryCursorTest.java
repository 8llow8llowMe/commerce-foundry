package com.commercefoundry.domainlayer.campaign.application.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery.Cursor;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 캠페인별 발송 이력 커서 (#230) — 캠페인 · 기간 · 상태에 묶인 정규형만 받는다. */
class CampaignDeliveryCursorTest {

    /** 자바스크립트 안전 정수(2^53)를 넘는 아이디. */
    private static final long CAMPAIGN_ID = 9_007_199_254_740_993L;
    private static final long DELIVERY_ID = 9_007_199_254_740_995L;
    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant CREATED_AT = Instant.parse("2026-11-20T01:02:03.000004Z");
    private static final Cursor NEXT = new Cursor(CREATED_AT, DELIVERY_ID);

    @ParameterizedTest(name = "{0}")
    @NullSource
    @EnumSource(MarketingDeliveryStatus.class)
    @DisplayName("같은 캠페인 · 기간 · 상태로 되돌려 보내면 그 위치부터 읽는 조건이 된다. 페이지 크기는 바꿔도 된다")
    void resumesTheSameConditions(MarketingDeliveryStatus status) {
        String encoded = CampaignDeliveryCursor.encode(CAMPAIGN_ID, query(FROM, TO, status), NEXT);

        assertThat(encoded).matches("[A-Za-z0-9_-]+");
        assertThat(CampaignDeliveryCursor.resume(encoded, CAMPAIGN_ID, new MarketingDeliveryHistoryQuery(FROM, TO, status, null, 100)))
            .isEqualTo(new MarketingDeliveryHistoryQuery(FROM, TO, status, NEXT, 100));
    }

    @Test
    @DisplayName("평문은 캠페인 · 기간 · 상태 · 생성 시각(마이크로초) · 예약 아이디다")
    void plainForm() {
        assertThat(plain(CampaignDeliveryCursor.encode(230L, query(FROM, TO, null), NEXT)))
            .isEqualTo("230.1793491200000000.1796083200000000.-.1795136523000004." + DELIVERY_ID);
        assertThat(plain(CampaignDeliveryCursor.encode(230L, query(FROM, TO, MarketingDeliveryStatus.SCHEDULED), NEXT)))
            .startsWith("230.1793491200000000.1796083200000000.SCHEDULED.");
    }

    @Test
    @DisplayName("다른 캠페인 · 기간 · 상태에서 받은 커서는 거절한다")
    void rejectsCursorsFromOtherConditions() {
        var scheduled = query(FROM, TO, MarketingDeliveryStatus.SCHEDULED);
        String encoded = CampaignDeliveryCursor.encode(CAMPAIGN_ID, scheduled, NEXT);

        assertInvalid(encoded, CAMPAIGN_ID + 1, scheduled);
        assertInvalid(encoded, CAMPAIGN_ID / 10, scheduled);
        assertInvalid(encoded, CAMPAIGN_ID, query(FROM.minusSeconds(1), TO, MarketingDeliveryStatus.SCHEDULED));
        assertInvalid(encoded, CAMPAIGN_ID, query(FROM, TO.plus(Duration.ofNanos(1_000)), MarketingDeliveryStatus.SCHEDULED));
        assertInvalid(encoded, CAMPAIGN_ID, query(FROM, TO, MarketingDeliveryStatus.OUTCOME_UNKNOWN));
        assertInvalid(encoded, CAMPAIGN_ID, query(FROM, TO, null));
        assertInvalid(CampaignDeliveryCursor.encode(CAMPAIGN_ID, query(FROM, TO, null), NEXT), CAMPAIGN_ID, scheduled);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        "", "1795136523000004", "1795136523000004.", ".5", "1795136523000004.0", "1795136523000004.-5", "01795136523000004.5", "1795136523000004.05",
        "+1795136523000004.5", " 1795136523000004.5", "1795136523000004.5.6", "1795136523000004.9223372036854775808", "9999999999999999999.5", "-1.5",
        "1793491199999999.5", "1796083200000000.5"
    })
    @DisplayName("위치가 깨졌거나 정규형이 아니거나 조회 기간 밖이면 거절한다")
    void rejectsMalformedPositions(String position) {
        assertInvalid(base64("230.1793491200000000.1796083200000000.-." + position), 230L, query(FROM, TO, null));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"", "!!!", "abc", "eyJpZCI6MX0", "커서"})
    void rejectsUnreadableCursors(String encoded) {
        assertInvalid(encoded, 230L, query(FROM, TO, null));
    }

    @Test
    @DisplayName("같은 위치를 다르게 적은 base64(패딩 · 남는 비트)도 거절한다")
    void rejectsNonCanonicalBase64() {
        String encoded = CampaignDeliveryCursor.encode(230L, query(FROM, TO, null), new Cursor(CREATED_AT, 55L));
        assertThat(encoded.length() % 4).as("패딩이 생기는 길이").isEqualTo(3);
        String otherTail = encoded.substring(0, encoded.length() - 1) + (char) (encoded.charAt(encoded.length() - 1) + 1);

        assertThat(plain(encoded + "=")).isEqualTo(plain(encoded));
        assertThat(plain(otherTail)).isEqualTo(plain(encoded));
        assertInvalid(encoded + "=", 230L, query(FROM, TO, null));
        assertInvalid(otherTail, 230L, query(FROM, TO, null));
    }

    @Test
    @DisplayName("가장 긴 커서는 받고, 200자를 넘으면 해석하지 않고 거절한다")
    void limitsTheLength() {
        Instant to = Instant.parse("9999-12-31T23:59:59.999999Z");
        var longest = query(to.minusSeconds(60), to, MarketingDeliveryStatus.SKIPPED_CART_INACTIVE);
        var next = new Cursor(to.minusSeconds(1), Long.MAX_VALUE);

        String encoded = CampaignDeliveryCursor.encode(Long.MAX_VALUE, longest, next);

        assertThat(encoded.length()).isLessThanOrEqualTo(200);
        assertThat(CampaignDeliveryCursor.resume(encoded, Long.MAX_VALUE, longest).after()).isEqualTo(next);
        assertInvalid("A".repeat(201), 230L, query(FROM, TO, null));
        assertInvalid("A".repeat(100_000), 230L, query(FROM, TO, null));
    }

    /** 원인 예외의 메시지에는 커서 조각이 들어 있어, 오류에 싣지 않는지도 함께 본다. */
    private static void assertInvalid(String encoded, long campaignId, MarketingDeliveryHistoryQuery query) {
        assertThatThrownBy(() -> CampaignDeliveryCursor.resume(encoded, campaignId, query)).isInstanceOfSatisfying(CampaignException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(CampaignErrorCode.DELIVERY_CURSOR_INVALID);
            assertThat(error).hasMessage(CampaignErrorCode.DELIVERY_CURSOR_INVALID.getMessage()).hasNoCause();
        });
    }

    private static MarketingDeliveryHistoryQuery query(Instant from, Instant to, MarketingDeliveryStatus status) {
        return new MarketingDeliveryHistoryQuery(from, to, status, null, 20);
    }

    private static String base64(String plain) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.US_ASCII));
    }

    private static String plain(String encoded) {
        return new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.US_ASCII);
    }
}
