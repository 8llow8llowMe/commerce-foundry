package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.domain.model.HandoffNoticeCode;
import java.time.Instant;
import java.util.Objects;

/**
 * 상담원 대기 안내 (#471) — 조회 시점 계산값이다. 저장 · 이벤트에 싣지 않는다.
 *
 * @param nextOpenAt 영업시간 밖일 때 다음 영업 시작 시각. 31일 안에 없으면 null
 * @param closesAt 영업시간 안일 때 지금 이어지는 영업시간이 끝나는 시각. 31일 안에 끝나지 않으면 null
 * @param expectedResponseMinutes 설정한 예상 응답 시간(분). 설정이 없으면 null
 */
public record HandoffNoticeInfo(HandoffNoticeCode code, Instant nextOpenAt, Instant closesAt, Integer expectedResponseMinutes) {

    public HandoffNoticeInfo {
        Objects.requireNonNull(code, "code");
    }

    public static HandoffNoticeInfo within(Instant closesAt, Integer expectedResponseMinutes) {
        return new HandoffNoticeInfo(HandoffNoticeCode.RECEIVED_WITHIN_HOURS, null, closesAt, expectedResponseMinutes);
    }

    public static HandoffNoticeInfo outside(Instant nextOpenAt, Integer expectedResponseMinutes) {
        return new HandoffNoticeInfo(HandoffNoticeCode.RECEIVED_OUTSIDE_HOURS, nextOpenAt, null, expectedResponseMinutes);
    }
}
