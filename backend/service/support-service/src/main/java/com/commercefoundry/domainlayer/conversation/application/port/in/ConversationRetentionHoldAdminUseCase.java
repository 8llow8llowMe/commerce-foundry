package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationRetentionHoldAdminResponses.Holds;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason;

/** 대화별 보존 보류 어드민 API(#470). 인가(CS_READ · CS_MANAGE)는 진입 어댑터가 먼저 확인한다. */
public interface ConversationRetentionHoldAdminUseCase {

    Holds get(long conversationId);

    /** 같은 사유로 이미 걸려 있으면 그대로 두고, 다른 사유로 걸려 있으면 409 {@code SUPPORT_032} 다. 대화 상태를 가리지 않는다. */
    Result place(long conversationId, ConversationRetentionHoldReason reason, long actorMemberId);

    /** 같은 사유로 이미 풀었으면 그대로 두고, 다른 사유로 풀었으면 409 {@code SUPPORT_032}, 그 대화의 보류가 아니면 404 {@code SUPPORT_033} 이다. */
    Holds release(long conversationId, long holdId, ConversationRetentionHoldReleaseReason reason, long actorMemberId);

    /** 새로 걸었는지(201)와 이미 걸려 있었는지(200)를 컨트롤러가 가른다. 응답 본문은 세 API 가 같다. */
    record Result(boolean created, Holds holds) {
    }
}
