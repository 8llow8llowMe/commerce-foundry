package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.info.PaymentRestorationObservationInfo;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRepositoryPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OutboxAlertStatePort;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentRestorationAlertPushPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState.Signal;
import com.commercefoundry.global.properties.PaymentRestorationAlertProperties;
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
 * 결제 반영 재고 복원 이상 알림의 판정 · 저장 (#808, {@code anomaly-notifications.md}). 한 관측으로 두 사고를 판정한다.
 *
 * <ul>
 *   <li>{@code RESTORE_AGING} — 가장 오래된 복원 대기가 {@code aging-threshold} 이상. CRITICAL.</li>
 *   <li>{@code RESTORE_HELD} — 사람 확인(HELD) 작업이 1건 이상, 즉시(임계 0). CRITICAL.</li>
 * </ul>
 * 두 상태 행은 언제나 {@code RESTORE_AGING} → {@code RESTORE_HELD} 순서로 NOWAIT 잠근다(교착 방지). 두 판정 중 하나라도 관측을 받지 않으면(신선도 ·
 * 워터마크 · 시계) 둘 다 저장하지 않는다 — 두 행의 워터마크가 함께 움직인다. 상태와 모든 수신자 알림은 한 트랜잭션이고, 실시간 전달은 커밋 뒤 최선이다.
 */
@Slf4j
@Component
public class PaymentRestorationAlertStateProcessor {
    static final String SOURCE_TYPE = "PAYMENT_RESTORATION_ALERT";
    static final String LINK = "/admin/payments";
    static final String HELD_STALLED = "사람 확인이 필요한 환불 대기 결제가 있습니다. 결제 화면에서 해당 건을 확인하거나 개발 담당자에게 알려 주세요.";
    static final String HELD_RECOVERED = "사람 확인이 필요하던 환불 대기 결제가 모두 정리되었습니다.";
    static final String AGING_RECOVERED = "환불 대기 결제의 재고 정리가 정상으로 돌아왔습니다.";

    private final OutboxAlertStatePort states;
    private final NotificationRepositoryPort notifications;
    private final PaymentRestorationAlertPushPort push;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;
    private final PaymentRestorationAlertProperties properties;
    private final LongSupplier ticker;

    public PaymentRestorationAlertStateProcessor(OutboxAlertStatePort states, NotificationRepositoryPort notifications,
                                                PaymentRestorationAlertPushPort push, SnowflakeIdGenerator ids, Clock clock,
                                                PaymentRestorationAlertProperties properties,
                                                @Qualifier("paymentRestorationAlertTicker") LongSupplier ticker) {
        this.states = states;
        this.notifications = notifications;
        this.push = push;
        this.ids = ids;
        this.clock = clock;
        this.properties = properties;
        this.ticker = ticker;
    }

    /** "환불 대기 결제의 재고 정리가 N분 넘게 끝나지 않았습니다. …" — N 은 설정한 임계(분, 최소 1). */
    static String agingStalled(Duration threshold) {
        return "환불 대기 결제의 재고 정리가 %d분 넘게 끝나지 않았습니다. 결제 화면에서 환불 대기 건을 확인해 주세요."
            .formatted(Math.max(1, threshold.toMinutes()));
    }

    @Transactional(timeout = 15)
    public void accept(PaymentRestorationObservationInfo sample, List<Long> recipients, Instant beforeHttp, Instant afterHttp, long started) {
        if (recipients.isEmpty() || recipients.size() > 1000) {
            throw new IllegalArgumentException("Invalid recipients");
        }
        // 잠금 순서 고정: RESTORE_AGING → RESTORE_HELD
        var previousAging = states.findLocked(OutboxAlertStatePort.RESTORE_AGING).orElse(null);
        var previousHeld = states.findLocked(OutboxAlertStatePort.RESTORE_HELD).orElse(null);
        var now = clock.instant();
        long elapsed = ticker.getAsLong() - started;
        if (afterHttp.isBefore(beforeHttp) || now.isBefore(afterHttp) || elapsed < 0 || elapsed > properties.maxObservationAge().toNanos()) {
            log.warn("Payment restoration observation rejected: local timing invalid");
            return;
        }
        var aging = OutboxAlertState.accept(previousAging, sample.observedAt(), sample.pendingCount(), sample.oldestPendingCreatedAt(),
            now, properties.agingThreshold(), properties.suppression(), properties.maxObservationAge());
        var held = OutboxAlertState.accept(previousHeld, sample.observedAt(), sample.heldCount(), sample.oldestHeldCreatedAt(),
            now, Duration.ZERO, properties.suppression(), properties.maxObservationAge());
        if (aging.state() == previousAging || held.state() == previousHeld) {
            log.warn("Payment restoration observation rejected: freshness or watermark invalid");
            return;
        }
        states.save(OutboxAlertStatePort.RESTORE_AGING, aging.state(), previousAging == null);
        states.save(OutboxAlertStatePort.RESTORE_HELD, held.state(), previousHeld == null);

        var saved = new ArrayList<Notification>();
        notify(saved, recipients, aging.signal(), agingStalled(properties.agingThreshold()), AGING_RECOVERED);
        notify(saved, recipients, held.signal(), HELD_STALLED, HELD_RECOVERED);
        if (saved.isEmpty()) {
            return;
        }
        var batch = List.copyOf(saved);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    push.enqueue(batch);
                } catch (RuntimeException ignored) {
                    log.warn("Payment restoration notification push unavailable; persisted notification remains available");
                }
            }
        });
    }

    private void notify(List<Notification> saved, List<Long> recipients, Signal signal, String stalledTitle, String recoveredTitle) {
        if (signal == Signal.NONE) {
            return;
        }
        boolean stalled = signal == Signal.STALLED;
        for (long recipient : recipients) {
            long id = ids.generateId();
            saved.add(notifications.insert(Notification.create(id, new NotificationRequest(NotificationKind.ANOMALY,
                stalled ? NotificationSeverity.CRITICAL : NotificationSeverity.INFO, stalled ? stalledTitle : recoveredTitle,
                LINK, recipient, SOURCE_TYPE, id))));
        }
    }
}
