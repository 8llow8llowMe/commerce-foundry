package com.commercefoundry.domainlayer.aiusage.application.exception;

/** Rolls back the reservation. Callers use their existing metering failure contract until the daily response is agreed. */
public class AiDailyBudgetExceededException extends IllegalStateException {

    public AiDailyBudgetExceededException() {
        super("기능별 일 AI 예산으로 예약할 수 없습니다.");
    }
}
