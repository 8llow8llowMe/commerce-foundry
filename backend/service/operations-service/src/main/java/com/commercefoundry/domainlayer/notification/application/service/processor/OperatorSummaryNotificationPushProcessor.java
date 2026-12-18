package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.port.out.OperatorSummaryNotificationPushPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 수신자별 요약 알림(#224)의 커밋 뒤 SSE 전달 경계. 다른 컨텍스트의 Facade 가 {@link OperatorSummaryNotificationProcessor#fanOut} 트랜잭션이
 * 커밋된 뒤 부르는 공개 진입이다(H8 — 최상위 Processor).
 *
 * <p>트랜잭션 안에서 부르면 실패한다(NEVER) — 롤백될 수 있는 알림을 먼저 보내지 않는다. 최선 전달이며 실패해도 저장을 되돌리지 않는다.
 */
@Component
@RequiredArgsConstructor
public class OperatorSummaryNotificationPushProcessor {

    private final OperatorSummaryNotificationPushPort push;

    /** @param notifications {@code fanOut} 이 돌려준 저장 결과(1~5,000건) */
    @Transactional(propagation = Propagation.NEVER)
    public void push(List<Notification> notifications) {
        if (notifications == null || notifications.isEmpty() || notifications.size() > 5000) {
            throw new IllegalArgumentException("Invalid operator summary push batch");
        }
        push.enqueue(List.copyOf(notifications));
    }
}
