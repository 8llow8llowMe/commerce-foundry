package com.commercefoundry.domainlayer.campaign.application.model;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 캠페인별 발송 이력의 다음 페이지 커서 (#230). 어드민 API 에는 불투명 문자열로 내린다 —
 * {@code <캠페인>.<시작>.<끝>.<상태 또는 ->.<생성 시각>.<예약>}(시각은 epoch 마이크로초)을 base64url(패딩 없음)로 감싼 값이다.
 *
 * <p>앞의 네 칸이 요청의 캠페인 · 기간 · 상태와 다르면 받지 않는다. 페이지 크기는 묶지 않는다. 서명은 두지 않는다 — 권한 · 캠페인 존재 · {@code campaign_id} 조건은
 * 커서와 무관하게 매 요청에 적용되므로, 값을 지어내도 자기가 볼 수 있는 이력 안에서 시작 위치만 바뀐다.
 */
public final class CampaignDeliveryCursor {

    // 19자리 아이디 둘 · 19자리 마이크로초 셋 · 가장 긴 상태 이름을 이어도 base64 로 200자를 넘지 않는다 — 더 긴 입력은 해석하지 않고 거절한다
    private static final int MAX_ENCODED_LENGTH = 200;
    private static final Pattern POSITION = Pattern.compile("(\\d{1,19})\\.(\\d{1,19})");

    private CampaignDeliveryCursor() {
    }

    /** {@code query} 로 읽은 페이지의 다음 위치. */
    public static String encode(long campaignId, MarketingDeliveryHistoryQuery query, MarketingDeliveryHistoryQuery.Cursor next) {
        String plain = scopeOf(campaignId, query) + toMicros(next.createdAt()) + '.' + next.deliveryId();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * 첫 페이지 조건({@code firstPage})을 커서 다음부터 읽는 조건으로 바꾼다. {@link #encode} 가 같은 캠페인 · 기간 · 상태로 만든 정규형이 아니면 400
     * {@code CAMPAIGN_112} 다. 원인 예외의 메시지에는 입력이 들어 있어 싣지 않는다.
     */
    public static MarketingDeliveryHistoryQuery resume(String encoded, long campaignId, MarketingDeliveryHistoryQuery firstPage) {
        if (encoded.isEmpty() || encoded.length() > MAX_ENCODED_LENGTH) {
            throw invalid();
        }
        try {
            String plain = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.US_ASCII);
            String scope = scopeOf(campaignId, firstPage);
            if (!plain.startsWith(scope)) {
                throw invalid();
            }
            Matcher position = POSITION.matcher(plain.substring(scope.length()));
            if (!position.matches()) {
                throw invalid();
            }
            var after = new MarketingDeliveryHistoryQuery.Cursor(toInstant(Long.parseLong(position.group(1))), Long.parseLong(position.group(2)));
            // 조회 조건이 기간 밖의 위치를 거절한다
            var resumed = new MarketingDeliveryHistoryQuery(
                firstPage.createdFromInclusive(), firstPage.createdToExclusive(), firstPage.status(), after, firstPage.size());
            // 앞자리 0 · 패딩 같은 다른 표기를 받지 않는다 — 같은 위치는 언제나 같은 문자열이다
            if (!encode(campaignId, firstPage, after).equals(encoded)) {
                throw invalid();
            }
            return resumed;
        } catch (IllegalArgumentException exception) {
            // base64 형식 · 자리 넘침(NumberFormatException) · 0 인 아이디 · 기간 밖
            throw invalid();
        }
    }

    private static String scopeOf(long campaignId, MarketingDeliveryHistoryQuery query) {
        return campaignId + "." + toMicros(query.createdFromInclusive()) + '.' + toMicros(query.createdToExclusive()) + '.'
            + (query.status() == null ? "-" : query.status().name()) + '.';
    }

    private static long toMicros(Instant instant) {
        return Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000L), instant.getNano() / 1_000);
    }

    private static Instant toInstant(long micros) {
        return Instant.ofEpochSecond(micros / 1_000_000L, micros % 1_000_000L * 1_000L);
    }

    private static CampaignException invalid() {
        return new CampaignException(CampaignErrorCode.DELIVERY_CURSOR_INVALID);
    }
}
