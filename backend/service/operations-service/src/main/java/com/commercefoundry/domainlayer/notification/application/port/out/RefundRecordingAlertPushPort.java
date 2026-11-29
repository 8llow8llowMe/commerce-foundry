package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import java.util.List;

/** 커밋된 환불 기록 연속 실패 알림의 최선 실시간 전달 (#727). 실패해도 저장된 알림 목록이 남는다. */
public interface RefundRecordingAlertPushPort {

    void enqueue(List<Notification> notifications);
}
