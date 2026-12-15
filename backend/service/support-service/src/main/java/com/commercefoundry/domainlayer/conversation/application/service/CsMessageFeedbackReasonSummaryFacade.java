package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackReasonSummaryInfo;
import com.commercefoundry.domainlayer.conversation.application.port.in.CsMessageFeedbackReasonSummaryUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackProcessor;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 운영자 피드백 사유별 기간 집계(#472). 두 집계를 같은 스냅숏으로 읽는 트랜잭션은 Processor 가 연다 — Facade 에 걸지 않는다.
 */
@Service
@RequiredArgsConstructor
public class CsMessageFeedbackReasonSummaryFacade implements CsMessageFeedbackReasonSummaryUseCase {
    private final CsMessageFeedbackProcessor feedbacks;

    @Override
    public CsMessageFeedbackReasonSummaryInfo read(Instant from, Instant to) {
        // PostgreSQL timestamp 로 표현할 수 없는 시각은 저장소에 닿기 전에 막는다(개선 목록 조회와 같은 범위).
        if (from == null || to == null || ConversationMetricsTime.outsideTimestampRange(from) || ConversationMetricsTime.outsideTimestampRange(to)) {
            throw new ConversationException(ConversationErrorCode.INVALID_REQUEST);
        }
        return feedbacks.readReasonSummary(from, to);
    }
}
