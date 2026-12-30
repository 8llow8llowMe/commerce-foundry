package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationRetentionSchedulerUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRetentionProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionCutoffs;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 묶음마다 새 트랜잭션이다 — 실패한 묶음만 되돌리고 앞 묶음은 남긴다. 잠근 뒤의 재확인이 그 사이 커밋된 전이를 봐야 하므로 READ_COMMITTED 로 고정한다
 * (REPEATABLE_READ 면 후보 조회 때의 스냅숏을 다시 읽는다).
 */
@Service
@RequiredArgsConstructor
public class ConversationRetentionSchedulerFacade implements ConversationRetentionSchedulerUseCase {
    private static final int TIMEOUT_SECONDS = 30;

    private final ConversationRetentionProcessor processor;
    private final Clock clock;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED, timeout = TIMEOUT_SECONDS, readOnly = true)
    public ConversationRetentionBatchInfo previewBatch(ConversationRetentionCutoffs cutoffs, long afterConversationId, int limit) {
        return processor.preview(cutoffs, afterConversationId, limit);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED, timeout = TIMEOUT_SECONDS)
    public ConversationRetentionBatchInfo eraseBatch(ConversationRetentionCutoffs cutoffs, long afterConversationId, int limit) {
        return processor.erase(cutoffs, afterConversationId, limit, clock.instant());
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED, timeout = TIMEOUT_SECONDS, readOnly = true)
    public long countUndated() {
        return processor.countUndated();
    }
}
