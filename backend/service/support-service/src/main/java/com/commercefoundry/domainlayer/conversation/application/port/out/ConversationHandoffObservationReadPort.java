package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.application.model.HandoffObservationCursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.WaitingHandoffQueryResult;
import java.time.Instant;
import java.util.List;

/** 장기 미수락 상담 관측 (#471) — 읽기 전용. */
public interface ConversationHandoffObservationReadPort {

    /**
     * 상담원 대기 중이고 이관 요청 시각이 {@code requestedAtOrBefore} 이하인 대화를 이관 요청 오래된 순 · 아이디 순으로 최대 {@code limit} 개.
     *
     * @param after 주면 (이관 요청 시각, 아이디)가 이 커서보다 뒤인 행만 — keyset 다음 페이지. 첫 페이지면 {@code null}
     */
    List<WaitingHandoffQueryResult> findWaitingRequestedAtOrBefore(Instant requestedAtOrBefore, HandoffObservationCursor after, int limit);
}
