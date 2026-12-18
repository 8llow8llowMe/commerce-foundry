package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import java.util.List;

/** 수신자별 요약 알림(#224)의 커밋 뒤 SSE 전달. 최선 전달이며 실패는 안에서 고정 사유 로그로 끝낸다 — 목록 조회로 따라잡는다. */
public interface OperatorSummaryNotificationPushPort {

    void enqueue(List<Notification> notifications);
}
