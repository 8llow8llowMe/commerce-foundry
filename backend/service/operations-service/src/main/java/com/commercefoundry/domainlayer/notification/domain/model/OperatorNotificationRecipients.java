package com.commercefoundry.domainlayer.notification.domain.model;

/**
 * 운영자 권한별 업무 알림 수신자 규칙 (#224). 수신자 조회(auth keyset 순회)와 수신자별 요약 알림 fan-out 이 같은 상한을 쓴다.
 */
public final class OperatorNotificationRecipients {

    /** 한 번에 다루는 수신자 상한. 조회는 넘으면 실패하고(절삭하지 않는다), fan-out 은 넘는 목록을 거절한다. */
    public static final int MAX_RECIPIENTS = 1000;

    private OperatorNotificationRecipients() {
    }
}
