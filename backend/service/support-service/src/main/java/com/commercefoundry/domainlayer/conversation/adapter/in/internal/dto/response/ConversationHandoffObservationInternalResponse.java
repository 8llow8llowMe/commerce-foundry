package com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import java.time.Instant;
import java.util.List;

/**
 * 장기 미수락 상담 관측 (#471). 영업시간 밖({@code CLOSED})이면 {@code items} 는 빈 목록이다.
 *
 * @param businessHours {@code OPEN} · {@code CLOSED} · {@code NOT_CONFIGURED}
 * @param items 대기 시작점부터 {@code minWaitMinutes} 이상 기다린 상담원 대기 대화, 오래 기다린 순(커서를 줬으면 그 뒤부터)
 * @param hasMore 커서 뒤에 조건을 만족하는 대화가 {@code size} 개보다 많은가 — 참이면 마지막 item 의 {@code handoffRequestedAt} · {@code conversationId} 를
 *     {@code afterHandoffRequestedAt} · {@code afterConversationId} 로 넘겨 다음 페이지를 읽는다
 */
public record ConversationHandoffObservationInternalResponse(
    Instant observedAt,

    CodeNameDescriptionMetadata businessHours,

    List<Item> items,

    boolean hasMore
) {

    /**
     * @param waitingSince 이관 요청 시각과 지금 이어지는 영업 구간 시작 중 늦은 쪽. 영업 구간 시작은 31일 안에서만 찾아 그보다 오래된 대기는 요청 시각이다
     *     (설정이 꺼져 있으면 이관 요청 시각)
     */
    public record Item(
        String conversationId,

        Instant handoffRequestedAt,

        Instant waitingSince
    ) {
    }
}
