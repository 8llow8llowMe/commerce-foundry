package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery.Cursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonSummaryQuery;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** 검증된 운영자 피드백의 추가·조회 전용 영속성 경계. */
public interface CsMessageFeedbackRepositoryPort {

    /**
     * 새 피드백 한 행을 바로 flush 해 넣고, DB 에 저장된 값(작성 시각은 DB 정밀도 마이크로초)으로 돌려준다 — 생성 직후 영수증과
     * 나중 {@link #findByMessageIdAndReviewerMemberId} 영수증의 작성 시각이 같다. 호출자 트랜잭션 안에서만 부른다(트랜잭션이 없으면 실패한다).
     *
     * <p>같은 메시지 · 같은 운영자 행이 이미 있으면(동시 삽입 포함) {@code ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT} 다.
     * 유일 위반 뒤 바깥 트랜잭션은 rollback-only 라, 기존 행 재조회는 그 트랜잭션이 끝난 뒤 밖(새 트랜잭션)에서 한다.
     * 실패한 트랜잭션 안에서 {@code REQUIRES_NEW} 로 부르면 조회는 되지만 바깥 커밋이 {@code UnexpectedRollbackException} 이 된다.
     * 대화 · 메시지 귀속과 AI 행 여부는 확인하지 않는다 — 호출자가 먼저 확인한다.
     */
    CsMessageFeedbackQueryResult insertAndFlush(CsMessageFeedback feedback);

    /**
     * 유일키 {@code (message_id, reviewer_member_id)} 그대로 찾는다. 대화 아이디는 조건에 넣지 않아 {@code conversationId} 가 요청과 다른 행도
     * 돌려준다 — 호출자가 대화 아이디를 함께 비교한다.
     */
    Optional<CsMessageFeedbackQueryResult> findByMessageIdAndReviewerMemberId(long messageId, long reviewerMemberId);

    /**
     * 메시지 아이디 묶음에 그 운영자가 남긴 피드백을 한 번에(in 절) 읽는다 — 메시지마다 단건 조회하지 않는다. 유일키상 메시지당 많아야 한 행이다.
     * 빈 묶음은 조회 없이 빈 목록이고 순서는 정하지 않는다. 대화 아이디는 조건에 넣지 않으므로 호출자가 비교한다.
     */
    List<CsMessageFeedbackQueryResult> findByMessageIdsAndReviewerMemberId(Collection<Long> messageIds, long reviewerMemberId);

    /**
     * 작성 시각 반개구간에서 저장된 피드백만 작성 시각 · 아이디 내림차순으로 읽는다.
     * 커서는 제외하고, 더 읽을 행이 있을 때 마지막 반환 행으로 다음 커서를 만든다.
     */
    Page findForImprovement(CsMessageFeedbackImprovementQuery query);

    /**
     * 작성 시각 반개구간의 피드백을 사유별로 센다 — 행 수와 서로 다른 메시지 수. 행이 없는 사유는 결과에 없고 순서는 정하지 않는다.
     * {@link #countAll} 과 같은 스냅숏으로 읽으려면 호출자가 반복 읽기 트랜잭션 하나에서 함께 부른다.
     */
    List<CsMessageFeedbackReasonCountQueryResult> countByReason(CsMessageFeedbackReasonSummaryQuery query);

    /** 작성 시각 반개구간의 전체 피드백 행 수와 사유와 무관한 서로 다른 메시지 수. 행이 없으면 둘 다 0 이다. */
    CsMessageFeedbackCountQueryResult countAll(CsMessageFeedbackReasonSummaryQuery query);

    /** 마지막 페이지 또는 빈 페이지의 nextCursor 는 null 이다. */
    record Page(List<CsMessageFeedbackQueryResult> items, Cursor nextCursor) {
        public Page {
            items = List.copyOf(items);
        }
    }
}
