package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.application.port.out.query.WaitingHandoffQueryResult;
import java.time.Instant;
import java.util.List;

/** 장기 미수락 상담 관측 (#471) — 읽기 전용. */
public interface ConversationHandoffObservationReadPort {

    /** 상담원 대기 중이고 이관 요청 시각이 {@code requestedAtOrBefore} 이하인 대화를 이관 요청 오래된 순 · 아이디 순으로 최대 {@code limit} 개. */
    List<WaitingHandoffQueryResult> findWaitingRequestedAtOrBefore(Instant requestedAtOrBefore, int limit);
}
