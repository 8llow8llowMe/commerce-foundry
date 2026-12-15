package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackImprovementPageInfo;
import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import com.commercefoundry.domainlayer.conversation.application.port.in.CsMessageFeedbackImprovementUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackProcessor;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 운영자 피드백 개선 목록 조회(#472). 읽기 한 번뿐이라 트랜잭션은 Processor 의 readOnly 하나로 충분하다 — Facade 에 걸지 않는다.
 */
@Service
@RequiredArgsConstructor
public class CsMessageFeedbackImprovementFacade implements CsMessageFeedbackImprovementUseCase {
    private final CsMessageFeedbackProcessor feedbacks;

    @Override
    public CsMessageFeedbackImprovementPageInfo read(Instant from, Instant to, int size, CsMessageFeedbackImprovementCursor after) {
        // PostgreSQL timestamp 로 표현할 수 없는 시각은 저장소에 닿기 전에 막는다(상담 지표 조회와 같은 범위).
        if (from == null || to == null || ConversationMetricsTime.outsideTimestampRange(from) || ConversationMetricsTime.outsideTimestampRange(to)) {
            throw new ConversationException(ConversationErrorCode.INVALID_REQUEST);
        }
        return feedbacks.readImprovements(from, to, size, after);
    }
}
