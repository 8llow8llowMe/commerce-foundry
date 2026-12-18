package com.commercefoundry.domainlayer.notification.application.port.in;

/** 상담 장기 미수락 재알림 한 주기 (#471 PR-2b). 실패는 안에서 고정 사유 로그로 끝내고 호출자에게 던지지 않는다. */
public interface CsHandoffReminderSchedulerUseCase {
    void observe();
}
