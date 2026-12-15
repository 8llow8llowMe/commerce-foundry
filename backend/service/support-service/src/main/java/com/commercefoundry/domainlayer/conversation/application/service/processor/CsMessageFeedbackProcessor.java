package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackImprovementInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackImprovementPageInfo;
import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery.Cursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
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
