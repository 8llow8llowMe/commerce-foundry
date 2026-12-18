package com.commercefoundry.domainlayer.notification.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * support 장기 미수락 관측 한 페이지 (#471 PR-2b). 대화 아이디 · 시각만 갖는다 — 고객 정보 · 메시지는 없다.
 *
 * @param observedAt 그 페이지 요청의 관측 시각(support 업무 시계). 경과는 이 시각으로 잰다
 * @param items      오래 기다린 순(이관 요청 시각, 대화 아이디 오름차순). 영업시간 밖이면 빈 목록이다
 * @param hasMore    커서 뒤에 더 있는가 — 참이면 마지막 item 이 다음 페이지의 커서다
 */
public record CsHandoffWaitingPage(Instant observedAt, List<Waiting> items, boolean hasMore) {

    public CsHandoffWaitingPage {
        Objects.requireNonNull(observedAt, "observedAt");
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        if (hasMore && items.isEmpty()) {
            // 이어 읽을 커서가 없다 — 받아들이면 같은 첫 페이지를 되풀이한다
            throw new IllegalArgumentException("hasMore without items");
        }
    }

    /** 다음 페이지 커서 — 마지막 item. {@code hasMore=false} 면 {@code null}. */
    public Cursor nextCursor() {
        if (!hasMore) {
            return null;
        }
        Waiting last = items.getLast();
        return new Cursor(last.handoffRequestedAt(), last.conversationId());
    }

    /**
     * @param waitingSince 대기 시작점 — 이관 요청 시각과 지금 이어지는 영업 구간 시작 중 늦은 쪽(support 가 정한다)
     */
    public record Waiting(long conversationId, Instant handoffRequestedAt, Instant waitingSince) {
        public Waiting {
            Objects.requireNonNull(handoffRequestedAt, "handoffRequestedAt");
            Objects.requireNonNull(waitingSince, "waitingSince");
            if (conversationId <= 0) {
                throw new IllegalArgumentException("conversationId");
            }
            if (waitingSince.isBefore(handoffRequestedAt)) {
                throw new IllegalArgumentException("waitingSince");
            }
        }

        /** keyset 순서 — (이관 요청 시각, 대화 아이디)가 커서보다 뒤인가. */
        public boolean isAfter(Cursor cursor) {
            int byTime = handoffRequestedAt.compareTo(cursor.handoffRequestedAt());
            return byTime > 0 || byTime == 0 && conversationId > cursor.conversationId();
        }
    }

    /** keyset 커서 — 직전 페이지 마지막 item 의 이관 요청 시각 · 대화 아이디. */
    public record Cursor(Instant handoffRequestedAt, long conversationId) {
        public Cursor {
            Objects.requireNonNull(handoffRequestedAt, "handoffRequestedAt");
            if (conversationId <= 0) {
                throw new IllegalArgumentException("conversationId");
            }
        }
    }
}
