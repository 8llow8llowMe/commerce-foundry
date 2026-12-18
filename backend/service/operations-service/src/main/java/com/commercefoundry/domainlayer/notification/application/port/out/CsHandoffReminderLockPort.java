package com.commercefoundry.domainlayer.notification.application.port.out;

/** 상담 장기 미수락 재알림(#471 PR-2b)의 인스턴스 간 단일 실행. 락을 얻지 못하면 {@code action} 을 실행하지 않고 돌아온다. */
public interface CsHandoffReminderLockPort {
    void runLocked(Runnable action);
}
