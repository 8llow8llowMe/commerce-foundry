package com.commercefoundry.domainlayer.product.application.port.in;

/** 고객 탈퇴 이벤트(auth-service)가 부르는 회원 연결 데이터 정리 (#1927). 진입은 {@code adapter/in/event} 리스너다. */
public interface MemberWithdrawnEventUseCase {

    /**
     * 탈퇴한 회원의 재입고 알림 신청을 모두 지운다. 신청이 없으면 0이고 오류가 아니다.
     *
     * @return 지운 신청 수
     */
    int deleteRestockAlerts(long memberId);
}
