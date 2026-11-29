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
 * @param finishedAt 끝 상태가 된 시각. 예약 중이면 null
 * @param version 낙관적 락 버전. 저장 전이면 null
 */
public record MarketingDelivery(
    long id, MarketingScenario scenario, long memberId, String subjectKey, Instant scheduledAt, MarketingDeliveryStatus status, Instant finishedAt, Long version
) {

    private static final Pattern SUBJECT_KEY = Pattern.compile("[A-Za-z0-9:_-]{1,100}");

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
    }

    public static boolean validSubjectKey(String subjectKey) {
        return subjectKey != null && SUBJECT_KEY.matcher(subjectKey).matches();
    }

    /** 새 예약. */
    public static MarketingDelivery schedule(long id, MarketingScenario scenario, long memberId, String subjectKey, Instant scheduledAt) {
        return new MarketingDelivery(id, scenario, memberId, subjectKey, scheduledAt, MarketingDeliveryStatus.SCHEDULED, null, null);
    }

    /** 스텁 발송 채널이 받았다 — 실제 발송이 아니다. */
    public MarketingDelivery acceptByStub(Instant now) {
        requireScheduled();
        return new MarketingDelivery(id, scenario, memberId, subjectKey, scheduledAt, MarketingDeliveryStatus.STUB_ACCEPTED, now, version);
    }

    /** 실행 직전 수신 동의가 없어 멈춘다. */
    public MarketingDelivery skipWithoutConsent(Instant now) {
        requireScheduled();
        return new MarketingDelivery(id, scenario, memberId, subjectKey, scheduledAt, MarketingDeliveryStatus.SKIPPED_NO_CONSENT, now, version);
    }

    private void requireScheduled() {
        if (status != MarketingDeliveryStatus.SCHEDULED) {
            throw new IllegalStateException("예약 상태가 아닌 발송입니다: " + status);
        }
    }
}
