package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationHandoffObservationInternalResponse;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffObservationCursor;

/** operations 의 상담 재알림이 주기 조회하는 장기 미수락 관측 (#471). */
public interface ConversationHandoffObservationInternalUseCase {

    /** @param after 다음 페이지 커서. 첫 페이지면 {@code null} */
    ConversationHandoffObservationInternalResponse observe(int minWaitMinutes, int size, HandoffObservationCursor after);
}
