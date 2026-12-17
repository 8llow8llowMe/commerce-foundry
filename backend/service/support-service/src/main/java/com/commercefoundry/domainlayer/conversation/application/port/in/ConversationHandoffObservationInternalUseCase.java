package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationHandoffObservationInternalResponse;

/** operations 의 상담 재알림이 주기 조회하는 장기 미수락 관측 (#471). */
public interface ConversationHandoffObservationInternalUseCase {
    ConversationHandoffObservationInternalResponse observe(int minWaitMinutes, int size);
}
