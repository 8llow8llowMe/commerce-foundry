package com.commercefoundry.domainlayer.conversation.application.info;

import java.time.Instant;
import java.util.List;

/**
 * 작성 시각 {@code [from, to)} 의 운영자 피드백 사유별 집계. {@code reasons} 는 모든 사유를 enum 선언 순서로 담고 행이 없는 사유는 0 이다.
 * 전체 {@code flaggedMessageCount} 는 사유와 무관한 서로 다른 메시지 수라, 한 메시지가 운영자별로 다른 사유를 받으면 사유별 합보다 작다.
 * 메모 · 운영자 · 대화 · 메시지 식별자는 싣지 않는다.
 */
public record CsMessageFeedbackReasonSummaryInfo(Instant from, Instant to, List<CsMessageFeedbackReasonCountInfo> reasons, long feedbackCount,
                                                 long flaggedMessageCount) {

    public CsMessageFeedbackReasonSummaryInfo {
        reasons = List.copyOf(reasons);
    }
}
