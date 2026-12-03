package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.CsMessageFeedbackEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.CsMessageFeedbackRepository;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class CsMessageFeedbackRepositoryAdapter implements CsMessageFeedbackRepositoryPort {

    private final CsMessageFeedbackRepository repository;

    @Override
    public void insert(CsMessageFeedback feedback) {
        repository.saveAndFlush(CsMessageFeedbackEntity.builder()
            .id(feedback.id())
            .conversationId(feedback.conversationId())
            .messageId(feedback.messageId())
            .reviewerMemberId(feedback.reviewerMemberId())
            .reason(feedback.reason())
            .maskedMemo(feedback.maskedMemo())
            .build());
    }

    @Override
    public Optional<CsMessageFeedbackQueryResult> find(long conversationId, long messageId, long reviewerMemberId) {
        return repository.findByConversationIdAndMessageIdAndReviewerMemberId(conversationId, messageId, reviewerMemberId)
            .map(row -> new CsMessageFeedbackQueryResult(new CsMessageFeedback(row.getId(), row.getConversationId(), row.getMessageId(),
                row.getReviewerMemberId(), row.getReason(), row.getMaskedMemo()), row.getCreatedAt()));
    }
}
