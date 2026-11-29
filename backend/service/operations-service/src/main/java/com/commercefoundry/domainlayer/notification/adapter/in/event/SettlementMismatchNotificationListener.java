package com.commercefoundry.domainlayer.notification.adapter.in.event;

import com.commercefoundry.domainlayer.notification.application.port.in.SettlementMismatchAlertUseCase;
import com.commercefoundry.domainlayer.settlementreconcile.domain.model.SettlementMismatchFoundEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 정산 대사 작업이 새 불일치를 찾으면 어드민 알림을 남긴다 (#219 PR2, {@code JobFinishedNotificationListener} 와 같은 이벤트 진입 — 다른 컨텍스트 domain 만 읽고
 * 자기 UseCase 만 부른다). 작업 핸들러는 트랜잭션 밖이라 이벤트는 호출 스레드에서 바로 처리된다 — 저장은 UseCase 의 짧은 트랜잭션이고 푸시는 그 커밋 뒤다.
 * 알림 실패는 작업을 실패시키지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SettlementMismatchNotificationListener {

    private final SettlementMismatchAlertUseCase settlementMismatchAlertUseCase;

    @EventListener
    public void alert(SettlementMismatchFoundEvent event) {
        try {
            settlementMismatchAlertUseCase.alert(event.jobId(), event.newMismatchCount());
        } catch (RuntimeException ignored) {
            log.warn("settlement_mismatch_alert_failed reason=listener");
        }
    }
}
