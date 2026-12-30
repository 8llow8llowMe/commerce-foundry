package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionCutoffs;

/** 보존 기간이 지난 상담 메시지 본문 정리(#470). 묶음 하나가 트랜잭션 하나이고, 묶음을 잇는 것은 스케줄러다. */
public interface ConversationRetentionSchedulerUseCase {

    /** 지울 건수만 센다. {@link #eraseBatch} 와 같은 판정이고 아무것도 잠그거나 바꾸지 않는다. */
    ConversationRetentionBatchInfo previewBatch(ConversationRetentionCutoffs cutoffs, long afterConversationId, int limit);

    /** 본문을 고정 문구로 덮는다. 되돌릴 수 없다. */
    ConversationRetentionBatchInfo eraseBatch(ConversationRetentionCutoffs cutoffs, long afterConversationId, int limit);

    /** 종료 상태인데 종료 기록이 없어 정리하지 않는, 본문이 남은 대화 수. */
    long countUndated();
}
