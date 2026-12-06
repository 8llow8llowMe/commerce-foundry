package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.port.out.ManualRefundAlertStatePort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationBatchInsertPort;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation.Category;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Settings;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Signal;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Timing;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ManualRefundAlertStateProcessor {
    private static final Settings SETTINGS = Settings.defaults();
    private static final String SOURCE = "MANUAL_REFUND_RECONCILIATION";
    private static final String LINK = "/admin/payments/refund-reconciliations";

    private final ManualRefundAlertStatePort states;
    private final NotificationBatchInsertPort notifications;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;
    private final LongSupplier ticker;

    public ManualRefundAlertStateProcessor(ManualRefundAlertStatePort states, NotificationBatchInsertPort notifications,
                                           SnowflakeIdGenerator ids, Clock clock, @Qualifier("manualRefundAlertTicker") LongSupplier ticker) {
        this.states = states;
        this.notifications = notifications;
        this.ids = ids;
        this.clock = clock;
        this.ticker = ticker;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 15)
    public Optional<Accepted> accept(ManualRefundAlertObservation sample, List<Long> recipients, FetchTiming fetch, boolean forceBaseline) {
        var recipientsSnapshot = validateRecipients(recipients);
        var previous = states.findLocked().orElse(null);
        var now = clock.instant();
        long elapsed = ticker.getAsLong() - fetch.startedNanos();
        if (fetch.afterHttp().isBefore(fetch.beforeHttp()) || now.isBefore(fetch.afterHttp())) {
            return Optional.empty();
        }
        var timing = new Timing(fetch.beforeHttp().truncatedTo(ChronoUnit.MICROS), fetch.afterHttp().truncatedTo(ChronoUnit.MICROS),
            now.truncatedTo(ChronoUnit.MICROS), elapsed);
        var decision = ManualRefundAlertPolicy.evaluate(previous, sample, timing, forceBaseline, SETTINGS);
        if (decision.state() == previous) {
            return Optional.empty();
        }

        if (previous == null) {
            states.insertInitial(decision.state());
        } else {
            states.updateLocked(decision.state());
        }

        var pending = new ArrayList<Notification>(decision.signals().size() * recipientsSnapshot.size());
        for (var category : Category.values()) {
            var signal = decision.signals().get(category);
            if (signal == null) {
                continue;
            }
            for (long recipient : recipientsSnapshot) {
                long id = ids.generateId();
                pending.add(Notification.create(id, new NotificationRequest(NotificationKind.ANOMALY, severity(category, signal),
                    title(category, signal), LINK, recipient, SOURCE, id)));
            }
        }
        return Optional.of(new Accepted(pending.isEmpty() ? List.of() : notifications.insertAll(pending)));
    }

    private static List<Long> validateRecipients(List<Long> recipients) {
        if (recipients == null || recipients.isEmpty() || recipients.size() > 1000) {
            throw new IllegalArgumentException("Invalid manual refund alert recipients");
        }
        var distinct = new HashSet<Long>();
        for (Long recipient : recipients) {
            if (recipient == null || recipient <= 0 || !distinct.add(recipient)) {
                throw new IllegalArgumentException("Invalid manual refund alert recipients");
            }
        }
        return List.copyOf(recipients);
    }

    private static NotificationSeverity severity(Category category, Signal signal) {
        if (signal == Signal.RESOLVED) {
            return NotificationSeverity.INFO;
        }
        return category == Category.PERMANENT_DIVERGENCE ? NotificationSeverity.CRITICAL : NotificationSeverity.WARNING;
    }

    private static String title(Category category, Signal signal) {
        String subject = switch (category) {
            case PERMANENT_DIVERGENCE -> "외부 환불과 주문 클레임의 영구 불일치";
            case RESTORATION_FAILED -> "외부 환불 후 재고 복원 실패";
            case ORDER_CLEANUP_FAILED -> "외부 환불 후 주문 정리 실패";
        };
        return subject + switch (signal) {
            case OPENED -> "가 관측되었습니다. 수동 환불 대사 목록을 확인해 주세요.";
            case REPEATED -> "가 계속 관측됩니다. 수동 환불 대사 목록을 확인해 주세요.";
            case RESOLVED -> " 관측 건이 현재 없습니다. 최종 주문 처리 상태는 별도로 확인해 주세요.";
        };
    }

    public record FetchTiming(Instant beforeHttp, Instant afterHttp, long startedNanos) {
    }

    /** 빈 알림과 표본 미수락을 구분한다. 호출자는 이 값의 커밋 이후에만 시작 기준선을 소비한다. */
    public record Accepted(List<Notification> notifications) {
        public Accepted {
            notifications = List.copyOf(notifications);
        }
    }
}
