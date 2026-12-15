package com.commercefoundry.domainlayer.conversation.application.port.out.query;

import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;

/** 기간 안 한 사유의 피드백 행 수(운영자 표시 수)와 그 사유로 표시된 서로 다른 메시지 수. */
public record CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason reason, long feedbackCount, long flaggedMessageCount) {
}
