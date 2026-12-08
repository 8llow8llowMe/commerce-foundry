package com.commercefoundry.domainlayer.notification.application.port.out;

import java.util.List;

/** 주문 조회 권한을 가진 활성 대표 관리자 전체를 읽는다. */
public interface OrderOutboxAlertRecipientPort {
    List<Long> findOrderOutboxRecipients();
}
