package com.commercefoundry.domainlayer.conversation.application.port.out.query;

/** 기간 안 전체 피드백 행 수와 사유와 무관하게 센 서로 다른 메시지 수. 행이 없으면 둘 다 0 이다. */
public record CsMessageFeedbackCountQueryResult(long feedbackCount, long flaggedMessageCount) {
}
