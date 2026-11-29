package com.commercefoundry.domainlayer.notification.application.service;

import com.commercefoundry.domainlayer.notification.application.port.in.SettlementMismatchAlertUseCase;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentAnomalyAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.SettlementMismatchAlertProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정산 대사 불일치 알림(#219 PR2) 한 번: 수신자(auth) → 저장(짧은 트랜잭션) → 커밋 뒤 SSE 전달.
 *
 * <p>수신자 조회가 원격 호출이라 Facade 에는 트랜잭션을 걸지 않는다 — 호출자 트랜잭션이 있어도 중단(NOT_SUPPORTED)해 HTTP 동안 커넥션을 쥐지 않고,
 * 저장 Processor 의 트랜잭션이 독립 커밋된 뒤에만 전달한다. 어느 단계든 실패하면 고정 사유만 로그로 남기고 끝낸다 — 알림이 정산 대사 작업을 실패시키지 않는다.
 * 로그에는 건수 · 아이디 · 예외 원문을 넣지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SettlementMismatchAlertFacade implements SettlementMismatchAlertUseCase {

    private final SettlementMismatchAlertProcessor alerts;
    private final PaymentAnomalyAlertPushProcessor push;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void alert(long jobId, long newMismatchCount) {
        List<Long> recipients;
        try {
            recipients = alerts.recipients();
        } catch (RuntimeException ignored) {
            log.warn("settlement_mismatch_alert_failed reason=recipient");
            return;
        }
        List<Notification> saved;
        try {
            saved = alerts.record(jobId, newMismatchCount, recipients);
        } catch (RuntimeException ignored) {
            log.warn("settlement_mismatch_alert_failed reason=storage");
            return;
        }
        try {
            // 최선 전달이며 실패해도 저장을 되돌리지 않는다 — 알림 목록 조회로 따라잡는다
            push.enqueue(saved);
        } catch (RuntimeException ignored) {
            log.warn("settlement_mismatch_alert_push_failed reason=postcommit");
        }
    }
}
