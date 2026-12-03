package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import java.util.Optional;

/** 검증된 운영자 피드백의 추가·조회 전용 영속성 경계. */
public interface CsMessageFeedbackRepositoryPort {

    void insert(CsMessageFeedback feedback);

    Optional<CsMessageFeedbackQueryResult> find(long conversationId, long messageId, long reviewerMemberId);
}
