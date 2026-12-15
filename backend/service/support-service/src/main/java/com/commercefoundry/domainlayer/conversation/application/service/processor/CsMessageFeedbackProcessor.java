package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackImprovementInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackImprovementPageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackReasonCountInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackReasonSummaryInfo;
import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery.Cursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonSummaryQuery;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 운영자 피드백 조회. 저장소 조회 결과(QueryResult)는 여기서 Info 로 바꿔 Facade · Presenter 로 새지 않게 한다. */
@Component
@RequiredArgsConstructor
public class CsMessageFeedbackProcessor {
    private final CsMessageFeedbackRepositoryPort feedbacks;

    /** 기간 · 페이지 크기 · 커서 위반은 400 {@code SUPPORT_100} 이다. 작성 운영자 식별자는 결과에 싣지 않는다. */
    @Transactional(readOnly = true)
    public CsMessageFeedbackImprovementPageInfo readImprovements(Instant from, Instant to, int size, CsMessageFeedbackImprovementCursor after) {
        CsMessageFeedbackRepositoryPort.Page page = feedbacks.findForImprovement(toQuery(from, to, size, after));
        Cursor next = page.nextCursor();
        return new CsMessageFeedbackImprovementPageInfo(page.items().stream().map(CsMessageFeedbackProcessor::toInfo).toList(),
            next == null ? null : new CsMessageFeedbackImprovementCursor(next.createdAt(), next.id()));
    }

    /**
     * 작성 시각 {@code [from, to)} 의 사유별 · 전체 집계. 두 쿼리가 같은 스냅숏을 읽어야 전체 행 수가 사유별 행 수의 합과 맞는다 — 반복 읽기 한 트랜잭션에 묶는다.
     * 호출자 트랜잭션에 합류하면 격리 수준이 무시되므로 지표 조회 선례처럼 항상 새 트랜잭션으로 연다.
     * 기간 순서 위반은 400 {@code SUPPORT_100} 이다. 행이 없는 사유도 0 으로 enum 선언 순서대로 채운다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public CsMessageFeedbackReasonSummaryInfo readReasonSummary(Instant from, Instant to) {
        CsMessageFeedbackReasonSummaryQuery query = toSummaryQuery(from, to);
        Map<CsMessageFeedbackReason, CsMessageFeedbackReasonCountQueryResult> byReason = new EnumMap<>(CsMessageFeedbackReason.class);
        feedbacks.countByReason(query).forEach(row -> byReason.put(row.reason(), row));
        var total = feedbacks.countAll(query);
        var reasons = Arrays.stream(CsMessageFeedbackReason.values()).map(reason -> {
            var row = byReason.get(reason);
            return row == null ? new CsMessageFeedbackReasonCountInfo(reason, 0, 0)
                : new CsMessageFeedbackReasonCountInfo(reason, row.feedbackCount(), row.flaggedMessageCount());
        }).toList();
        return new CsMessageFeedbackReasonSummaryInfo(from, to, reasons, total.feedbackCount(), total.flaggedMessageCount());
    }

    private static CsMessageFeedbackReasonSummaryQuery toSummaryQuery(Instant from, Instant to) {
        try {
            return new CsMessageFeedbackReasonSummaryQuery(from, to);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ConversationException(ConversationErrorCode.INVALID_REQUEST);
        }
    }

    // 조회 모델 생성자가 기간 순서 · 크기 · 커서의 기간 포함 · 마이크로초 정밀도를 모두 판정한다 — 같은 규칙을 여기서 다시 쓰지 않는다.
    private static CsMessageFeedbackImprovementQuery toQuery(Instant from, Instant to, int size, CsMessageFeedbackImprovementCursor after) {
        try {
            Cursor cursor = after == null ? null : new Cursor(after.createdAt(), after.id());
            return new CsMessageFeedbackImprovementQuery(from, to, size, cursor);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ConversationException(ConversationErrorCode.INVALID_REQUEST);
        }
    }

    private static CsMessageFeedbackImprovementInfo toInfo(CsMessageFeedbackQueryResult row) {
        var feedback = row.feedback();
        return new CsMessageFeedbackImprovementInfo(feedback.id(), feedback.conversationId(), feedback.messageId(), feedback.reason(),
            feedback.maskedMemo(), row.createdAt());
    }
}
