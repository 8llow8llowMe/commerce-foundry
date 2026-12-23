package com.commercefoundry.domainlayer.campaign.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 마케팅 발송 예약 한 건 (#230 PR-C1). 받는 사람은 회원 아이디만 갖는다 — 이름 · 연락처 · 이메일 · 주소는 저장하지 않는다(발송 직전에 채널이 auth 에서 읽는다, C3).
 * 같은 시나리오 · 회원 · 대상({@code subjectKey}) 은 한 건이다(DB 유니크 키).
 *
 * @param subjectKey 시나리오 안에서 무엇에 대한 메시지인지 — 예: 재입고 SKU 아이디, 장바구니 판정 단위. 개인정보를 넣지 않는다({@code [A-Za-z0-9:_-]{1,100}})
 * @param scheduledAt 실행할 시각 — 야간 발송 제한 창 밖이다
 * @param finishedAt 자동 실행을 닫은 시각 또는 확정 응답 기록 시각. 예약 중이면 null
 * @param version 낙관적 락 버전. 저장 전이면 null
 * @param campaignId 예약할 때 같은 시나리오에서 진행 중이던 캠페인 아이디(#230). 없었으면 null 이고, 한 번 정하면 바꾸지 않는다 — 기록일 뿐 발송 여부를 정하지 않는다
 */
public record MarketingDelivery(
    long id, MarketingScenario scenario, long memberId, String subjectKey, Instant scheduledAt, MarketingDeliveryStatus status, Instant finishedAt, Long version,
    Long campaignId
) {

    private static final Pattern SUBJECT_KEY = Pattern.compile("[A-Za-z0-9:_-]{1,100}");
    private static final String CART_PREFIX = "cart:";
    /** order-service 회차 판정 API 의 {@code expectedGeneration} 형식과 같다. */
    private static final Pattern CART_GENERATION = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    public MarketingDelivery {
        Objects.requireNonNull(scenario, "scenario");
        Objects.requireNonNull(subjectKey, "subjectKey");
        Objects.requireNonNull(scheduledAt, "scheduledAt");
        Objects.requireNonNull(status, "status");
        if (memberId <= 0) {
            throw new IllegalArgumentException("회원 아이디는 양수여야 합니다.");
        }
        if (!SUBJECT_KEY.matcher(subjectKey).matches()) {
            throw new IllegalArgumentException("subjectKey 형식이 아닙니다.");
        }
        if (status.finished() != (finishedAt != null)) {
            throw new IllegalArgumentException("끝 상태와 끝난 시각이 맞지 않습니다: " + status);
        }
        if (campaignId != null && campaignId <= 0) {
            throw new IllegalArgumentException("캠페인 아이디는 없거나 양수여야 합니다.");
        }
    }

    public static boolean validSubjectKey(String subjectKey) {
        return subjectKey != null && SUBJECT_KEY.matcher(subjectKey).matches();
    }

    /** 진행 중 캠페인이 없는 새 예약. */
    public static MarketingDelivery schedule(long id, MarketingScenario scenario, long memberId, String subjectKey, Instant scheduledAt) {
        return schedule(id, scenario, memberId, subjectKey, scheduledAt, null);
    }

    /**
     * 새 예약.
     *
     * @param campaignId 지금 이 시나리오에서 진행 중인 캠페인. 없으면 null
     */
    public static MarketingDelivery schedule(long id, MarketingScenario scenario, long memberId, String subjectKey, Instant scheduledAt, Long campaignId) {
        return new MarketingDelivery(id, scenario, memberId, subjectKey, scheduledAt, MarketingDeliveryStatus.SCHEDULED, null, null, campaignId);
    }

    /** 채널 호출 전에 미확정 상태를 커밋해 다른 실행의 자동 재호출을 막는다. */
    public MarketingDelivery beginChannelAttempt(Instant now) {
        requireScheduled();
        return withOutcome(MarketingDeliveryStatus.OUTCOME_UNKNOWN, now);
    }

    /** 호출 권한을 확보한 실행이 자신이 저장한 버전으로 확정 응답을 기록한다. */
    public MarketingDelivery recordChannelResult(MarketingChannelResult result, Instant now) {
        if (status != MarketingDeliveryStatus.OUTCOME_UNKNOWN) {
            throw new IllegalStateException("미확정 상태가 아닌 발송입니다: " + status);
        }
        return switch (result) {
            case STUB_ACCEPTED -> withOutcome(MarketingDeliveryStatus.STUB_ACCEPTED, now);
            case TEST_ACCEPTED -> withOutcome(MarketingDeliveryStatus.TEST_ACCEPTED, now);
            case REJECTED -> withOutcome(MarketingDeliveryStatus.CHANNEL_REJECTED, now);
            case UNKNOWN -> this;
        };
    }

    /** 실행 직전 수신 동의가 없어 멈춘다. */
    public MarketingDelivery skipWithoutConsent(Instant now) {
        requireScheduled();
        return withOutcome(MarketingDeliveryStatus.SKIPPED_NO_CONSENT, now);
    }

    /** 실행 직전 장바구니 회차가 더 이상 유효하지 않아 멈춘다(장바구니 이탈 시나리오). */
    public MarketingDelivery skipInactiveCart(Instant now) {
        requireScheduled();
        if (scenario != MarketingScenario.ABANDONED_CART) {
            throw new IllegalStateException("장바구니 이탈 예약이 아닙니다: " + scenario);
        }
        return withOutcome(MarketingDeliveryStatus.SKIPPED_CART_INACTIVE, now);
    }

    /**
     * 장바구니 이탈 예약의 회차 UUID — {@code subjectKey} 의 {@code cart:} 뒤 값이다. 다른 시나리오거나 형식이 다르면 null.
     */
    public String cartGeneration() {
        if (scenario != MarketingScenario.ABANDONED_CART || !subjectKey.startsWith(CART_PREFIX)) {
            return null;
        }
        String generation = subjectKey.substring(CART_PREFIX.length());
        return CART_GENERATION.matcher(generation).matches() ? generation : null;
    }

    private MarketingDelivery withOutcome(MarketingDeliveryStatus outcome, Instant now) {
        return new MarketingDelivery(id, scenario, memberId, subjectKey, scheduledAt, outcome, now, version, campaignId);
    }

    private void requireScheduled() {
        if (status != MarketingDeliveryStatus.SCHEDULED) {
            throw new IllegalStateException("예약 상태가 아닌 발송입니다: " + status);
        }
    }
}
