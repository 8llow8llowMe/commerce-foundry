package com.commercefoundry.domainlayer.aiusage.application.exception;

/** 같은 호출 소유자의 작업 키를 다른 예약 입력에 재사용했다. */
public final class AiUsageOperationConflictException extends IllegalStateException {

    public AiUsageOperationConflictException() {
        super("AI 예약 작업 키의 최초 입력과 일치하지 않습니다.");
    }
}
