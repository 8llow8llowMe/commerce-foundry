package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.info.RefundRecordingObservationInfo;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRepositoryPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OutboxAlertStatePort;
import com.commercefoundry.domainlayer.notification.application.port.out.RefundRecordingAlertPushPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState.Signal;
import com.commercefoundry.global.properties.RefundRecordingAlertProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 환불 기록 연속 실패 이상 알림의 판정 · 저장 (#727, {@code anomaly-notifications.md} "환불 기록 연속 실패 이상 알림").
 * order 가 기준 횟수 이상 잇달아 실패한 클레임만 세어 주므로 1건이라도 있으면 즉시(임계 0) 사고다. WARNING — 결제사 환불은 이미 끝났고
 * 주문 반영만 밀린 상태라 돈은 안전하다. 사고 중 신선한 0 관측에서 해소 INFO 를 한 번 저장한다.
 *
 * <p>상태 행 {@code REFUND_RECORDING} 하나를 NOWAIT 잠그고 #477 A3b · #808 과 같은 {@link OutboxAlertState#accept} 로 판정한다. 상태와 모든 수신자 알림은
 * 한 트랜잭션이고, 실시간 전달은 커밋 뒤 최선이다. 알림 문구에는 건수 · 클레임 번호 · 고객 정보를 싣지 않는다.
 */
@Slf4j
@Component
public class RefundRecordingAlertStateProcessor {

    static final String SOURCE_TYPE = "REFUND_RECORDING_ALERT";
    static final String LINK = "/admin/claims";
    static final String STALLED = "결제사 환불은 끝났지만 주문에 반영되지 않는 취소 · 반품이 있습니다. 클레임 화면에서 환불 대기 건을 확인하거나 개발 담당자에게 알려 주세요.";
    static final String RECOVERED = "주문에 반영되지 않던 취소 · 반품 환불이 모두 정리되었습니다.";

    private final OutboxAlertStatePort states;
    private final NotificationRepositoryPort notifications;
    private final RefundRecordingAlertPushPort push;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;
    private final RefundRecordingAlertProperties properties;
    private final LongSupplier ticker;

    public RefundRecordingAlertStateProcessor(OutboxAlertStatePort states, NotificationRepositoryPort notifications, RefundRecordingAlertPushPort push,
                                              SnowflakeIdGenerator ids, Clock clock, RefundRecordingAlertProperties properties,
                                              @Qualifier("refundRecordingAlertTicker") LongSupplier ticker) {
        this.states = states;
        this.notifications = notifications;
        this.push = push;
        this.ids = ids;
        this.clock = clock;
        this.properties = properties;
        this.ticker = ticker;
    }

    @Transactional(timeout = 15)
    public void accept(RefundRecordingObservationInfo sample, List<Long> recipients, Instant beforeHttp, Instant afterHttp, long started) {
        if (recipients.isEmpty() || recipients.size() > 1000) {
            throw new IllegalArgumentException("Invalid recipients");
        }
        var previous = states.findLocked(OutboxAlertStatePort.REFUND_RECORDING).orElse(null);
        var now = clock.instant();
        long elapsed = ticker.getAsLong() - started;
        if (afterHttp.isBefore(beforeHttp) || now.isBefore(afterHttp) || elapsed < 0 || elapsed > properties.maxObservationAge().toNanos()) {
            log.warn("Refund recording observation rejected: local timing invalid");
            return;
        }
        var decision = OutboxAlertState.accept(previous, sample.observedAt(), sample.stuckCount(), sample.oldestFirstFailedAt(), now, Duration.ZERO,
            properties.suppression(), properties.maxObservationAge());
        if (decision.state() == previous) {
            log.warn("Refund recording observation rejected: freshness or watermark invalid");
            return;
        }
        states.save(OutboxAlertStatePort.REFUND_RECORDING, decision.state(), previous == null);
        if (decision.signal() == Signal.NONE) {
            return;
        }
        boolean stalled = decision.signal() == Signal.STALLED;
        var saved = new ArrayList<Notification>();
        for (long recipient : recipients) {
            long id = ids.generateId();
            saved.add(notifications.insert(Notification.create(id, new NotificationRequest(NotificationKind.ANOMALY,
                stalled ? NotificationSeverity.WARNING : NotificationSeverity.INFO, stalled ? STALLED : RECOVERED, LINK, recipient, SOURCE_TYPE, id))));
        }
        var batch = List.copyOf(saved);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    push.enqueue(batch);
                } catch (RuntimeException ignored) {
                    log.warn("Refund recording notification push unavailable; persisted notification remains available");
                }
            }
        });
    }
}
