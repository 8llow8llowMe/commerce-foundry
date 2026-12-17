package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.domain.model.BusinessHoursState;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 장기 미수락 상담 관측 (#471) — 조회 시점 계산값이다. 저장하지 않는다.
 *
 * @param observedAt 관측 기준 시각(마이크로초 미만 버림)
 * @param items 오래 기다린 순 · 최대 size 개(커서를 줬으면 그 뒤부터)
 * @param hasMore 커서 뒤에 조건을 만족하는 대화가 size 개보다 많은가 — 참이면 마지막 item 을 다음 커서로 다시 조회한다
 */
public record HandoffObservationInfo(Instant observedAt, BusinessHoursState businessHours, List<Item> items, boolean hasMore) {

    public HandoffObservationInfo {
        Objects.requireNonNull(observedAt, "observedAt");
        Objects.requireNonNull(businessHours, "businessHours");
        items = List.copyOf(items);
    }

    public static HandoffObservationInfo empty(Instant observedAt, BusinessHoursState businessHours) {
        return new HandoffObservationInfo(observedAt, businessHours, List.of(), false);
    }

    /**
     * @param waitingSince 대기 시작점 — 이관 요청 시각과 지금 이어지는 영업 구간 시작 중 늦은 쪽. 영업 구간 시작은 31일 안에서만 찾아,
     *     그보다 오래된 대기는 요청 시각이다(영업시간 설정이 꺼져 있어도 요청 시각)
     */
    public record Item(long conversationId, Instant handoffRequestedAt, Instant waitingSince) {
    }
}
