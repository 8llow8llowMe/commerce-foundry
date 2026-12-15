package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;

/** 한 사유의 피드백 행 수(운영자 표시 수)와 그 사유로 표시된 서로 다른 메시지 수. 기간 안에 행이 없으면 둘 다 0 이다. */
public record CsMessageFeedbackReasonCountInfo(CsMessageFeedbackReason reason, long feedbackCount, long flaggedMessageCount) {
}
