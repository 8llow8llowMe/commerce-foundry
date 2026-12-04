package com.commercefoundry.domainlayer.reorderexplanation.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;

public enum ReorderExplanationJobFailure {
    INPUT_INVALID("재주문 설명에 필요한 입력을 확인할 수 없습니다."),
    SNAPSHOT_STALE("재주문 추천이 갱신되었습니다. 최신 화면에서 다시 요청해 주세요."),
    SNAPSHOT_UNAVAILABLE("재주문 추천을 확인하지 못했습니다."),
    SNAPSHOT_UNAVAILABLE_RESERVED("전송 예약 뒤 재주문 추천을 확인하지 못했습니다."),
    SEND_UNKNOWN("설명 요청의 전송 여부를 확인할 수 없습니다."),
    NOT_SENT("설명 요청을 보내지 못했습니다."),
    BUDGET_EXCEEDED("AI 사용량 한도에 도달해 재주문 설명을 만들지 못했습니다."),
    RESULT_INVALID("설명 결과의 형식이 올바르지 않습니다.");

    private final String notice;

    ReorderExplanationJobFailure(String notice) {
        this.notice = notice;
    }

    public JobExecutionException failure() {
        return new JobExecutionException(code(), this == SNAPSHOT_UNAVAILABLE, notice);
    }

    private String code() {
        return "REORDER_EXPLANATION_" + name();
    }

    public static String notice(String errorCode) {
        for (ReorderExplanationJobFailure failure : values()) {
            if (failure.code().equals(errorCode)) {
                return failure.notice;
            }
        }
        return null;
    }
}
