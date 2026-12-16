package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.CsMessageFeedbackEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.CsMessageFeedbackRepository;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery.Cursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonSummaryQuery;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import com.commercefoundry.persistence.util.ConstraintViolations;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// 같은 컨텍스트의 application/mapper(MapStruct) 대신 여기서 직접 매핑한다 — @Immutable 엔티티라 setter 없이 builder 로만 만들어 MapStruct 가 생성할 코드가 없고,
// 반환이 domain 이 아니라 DB 작성 시각을 붙인 QueryResult 라 이 어댑터 밖에서 쓸 곳이 없다
@Repository
@RequiredArgsConstructor
public class CsMessageFeedbackRepositoryAdapter implements CsMessageFeedbackRepositoryPort {

    static final String UNIQUE_REVIEWER_CONSTRAINT = "uk_support_cs_message_feedback_message_id_reviewer_member_id";

    private final CsMessageFeedbackRepository repository;
    private final EntityManager entityManager;

    /**
     * 유일 위반은 커밋이 아니라 이 flush 에서 나야 도메인 오류로 바꿀 수 있다. 저장 직후 DB 에서 다시 읽는다 — 감사 리스너가 채운 작성 시각은
     * 메모리에서 나노초까지 있지만 칸은 마이크로초라, 그대로 돌려주면 첫 영수증과 재조회 영수증의 시각이 달라진다.
     * {@code @Immutable} 엔티티는 {@code refresh} 를 받지 않아(UnsupportedLockAttemptException) 영속성 컨텍스트에서 떼고 다시 조회한다.
     * {@code MANDATORY} — flush · detach · 재조회가 호출자의 한 트랜잭션 안이어야 해서, 트랜잭션 없이 부르면 바로 실패시킨다.
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public CsMessageFeedbackQueryResult insertAndFlush(CsMessageFeedback feedback) {
        CsMessageFeedbackEntity saved;
        try {
            saved = repository.saveAndFlush(CsMessageFeedbackEntity.builder()
                .id(feedback.id())
                .conversationId(feedback.conversationId())
                .messageId(feedback.messageId())
                .reviewerMemberId(feedback.reviewerMemberId())
                .reason(feedback.reason())
                .maskedMemo(feedback.maskedMemo())
                .build());
        } catch (DataIntegrityViolationException exception) {
            if (ConstraintViolations.violates(exception, UNIQUE_REVIEWER_CONSTRAINT)) {
                throw new ConversationException(ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT);
            }
            throw exception;
        }
        entityManager.detach(saved);
        return repository.findById(saved.getId()).map(CsMessageFeedbackRepositoryAdapter::toResult)
            .orElseThrow(() -> new IllegalStateException("Inserted conversation feedback is not readable"));
    }

    @Override
    public Optional<CsMessageFeedbackQueryResult> findByMessageIdAndReviewerMemberId(long messageId, long reviewerMemberId) {
        return repository.findByMessageIdAndReviewerMemberId(messageId, reviewerMemberId).map(CsMessageFeedbackRepositoryAdapter::toResult);
    }

    @Override
    public List<CsMessageFeedbackQueryResult> findByMessageIdsAndReviewerMemberId(Collection<Long> messageIds, long reviewerMemberId) {
        if (messageIds.isEmpty()) {
            return List.of();
        }
        return repository.findByMessageIdInAndReviewerMemberId(messageIds, reviewerMemberId).stream().map(CsMessageFeedbackRepositoryAdapter::toResult).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Page findForImprovement(CsMessageFeedbackImprovementQuery query) {
        Instant fromInclusive = ceilToMicrosecond(query.fromInclusive());
        Instant toExclusive = ceilToMicrosecond(query.toExclusive());
        Cursor after = query.after();
        Limit limit = Limit.of(query.size() + 1);
        List<CsMessageFeedbackEntity> rows = after == null
            ? repository.findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtDescIdDesc(fromInclusive, toExclusive, limit)
            : repository.findForImprovementAfter(fromInclusive, toExclusive, after.createdAt(), after.id(), limit);

        int itemCount = Math.min(rows.size(), query.size());
        var items = rows.subList(0, itemCount).stream().map(CsMessageFeedbackRepositoryAdapter::toResult).toList();
        if (rows.size() > itemCount) {
            var last = items.getLast();
            return new Page(items, new Cursor(last.createdAt(), last.feedback().id()));
        }
        return new Page(items, null);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CsMessageFeedbackReasonCountQueryResult> countByReason(CsMessageFeedbackReasonSummaryQuery query) {
        return repository.countByReason(ceilToMicrosecond(query.fromInclusive()), ceilToMicrosecond(query.toExclusive()));
    }

    @Override
    @Transactional(readOnly = true)
    public CsMessageFeedbackCountQueryResult countAll(CsMessageFeedbackReasonSummaryQuery query) {
        return repository.countAll(ceilToMicrosecond(query.fromInclusive()), ceilToMicrosecond(query.toExclusive()));
    }

    // 저장 시각은 마이크로초 단위라 두 경계를 올림해도 >= 시작과 < 끝의 판정은 같다.
    private static Instant ceilToMicrosecond(Instant value) {
        int nanosWithinMicrosecond = value.getNano() % 1_000;
        return nanosWithinMicrosecond == 0 ? value : value.plusNanos(1_000 - nanosWithinMicrosecond);
    }

    private static CsMessageFeedbackQueryResult toResult(CsMessageFeedbackEntity row) {
        return new CsMessageFeedbackQueryResult(new CsMessageFeedback(row.getId(), row.getConversationId(), row.getMessageId(),
            row.getReviewerMemberId(), row.getReason(), row.getMaskedMemo()), row.getCreatedAt());
    }
}
