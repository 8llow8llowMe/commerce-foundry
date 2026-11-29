package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import java.util.List;

/** 커밋된 결제 반영 재고 복원 알림의 최선 실시간 전달 (#808). 실패해도 저장된 알림 목록이 남는다. */
public interface PaymentRestorationAlertPushPort {
    void enqueue(List<Notification> notifications);
}
