package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.IntFunction;

/**
 * 탐지 스캔 한 번이 보낼 요약 알림 한 건(수신자마다 같은 요약, #224). 종류별 규칙 Processor 가 만들고 스캔 Facade 가 수신자별로 저장한다.
 * 제목 · 링크에는 건수 · 기준 시간 · 고정 화면 경로만 둔다 — 원천 아이디 · 주문번호 · 고객 정보 · 금액을 넣지 않는다.
 *
 * @param alerted 같은 트랜잭션에서 {@code markAlerted} 에 넘길 결과(저장 뒤 버전). 재알림이면 비어 있다
 */
public record AssistantFindingAlert(
    NotificationKind kind, NotificationSeverity severity, String title, String linkPath, String sourceType, List<AssistantFinding> alerted
) {

    public AssistantFindingAlert {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(linkPath, "linkPath");
        Objects.requireNonNull(sourceType, "sourceType");
        alerted = List.copyOf(Objects.requireNonNull(alerted, "alerted"));
    }

    /**
     * 반영 결과로 보낼 알림을 정한다(종류 공통 규칙). 거부된 스캔은 보내지 않는다. 알림 대기(새로 열렸거나 다시 열렸거나 단계가 오른 결과)가 있으면
     * 대기 중 가장 높은 심각도로 그 대기를 알리고, 없으면 재알림 간격(0 = 끔)이 지났고 OPEN 이 남았을 때만 남은 건수로 다시 알린다.
     *
     * @param reminderInterval 재알림 간격. 0 이면 재알림 없음
     * @param now 지금(로컬 시각). 마이크로초로 잘라 마지막 알림 시각과 비교한다
     * @param defaultSeverity 대기가 있는데 심각도를 정할 수 없을 때 · 재알림의 심각도
     * @param newTitle 알림 대기 목록 → 제목
     * @param reminderTitle OPEN 수 → 재알림 제목
     */
    static Optional<AssistantFindingAlert> plan(
        AssistantFindingRecordResult result, Duration reminderInterval, Instant now, AssistantFinding.Severity defaultSeverity,
        Function<List<AssistantFinding>, String> newTitle, IntFunction<String> reminderTitle, String linkPath, String sourceType
    ) {
        Objects.requireNonNull(result, "result");
        if (!result.accepted()) {
            return Optional.empty();
        }
        var pending = result.pendingAlerts();
        if (!pending.isEmpty()) {
            var severity = notificationSeverity(result.highestPendingSeverity().orElse(defaultSeverity));
            return Optional.of(new AssistantFindingAlert(NotificationKind.ANOMALY, severity, newTitle.apply(pending), linkPath, sourceType, pending));
        }
        if (!reminderDue(result, reminderInterval, now)) {
            return Optional.empty();
        }
        return Optional.of(new AssistantFindingAlert(NotificationKind.ANOMALY, notificationSeverity(defaultSeverity), reminderTitle.apply(result.openCount()),
            linkPath, sourceType, List.of()));
    }

    private static boolean reminderDue(AssistantFindingRecordResult result, Duration reminderInterval, Instant now) {
        if (reminderInterval.isZero() || result.openCount() == 0 || result.scan() == null) {
            return false;
        }
        Instant lastAlertAt = result.scan().lastAlertAt();
        return lastAlertAt == null || !lastAlertAt.plus(reminderInterval).isAfter(now.truncatedTo(ChronoUnit.MICROS));
    }

    /** 탐지 심각도 → 알림 심각도. 같은 세 단계다. */
    static NotificationSeverity notificationSeverity(AssistantFinding.Severity severity) {
        return switch (severity) {
            case INFO -> NotificationSeverity.INFO;
            case WARNING -> NotificationSeverity.WARNING;
            case CRITICAL -> NotificationSeverity.CRITICAL;
        };
    }

    /** 분 단위 기준 시간을 제목용으로 쓴다 — 시간으로 나누어떨어지면 "48시간", 아니면 "90분". */
    static String thresholdText(Duration threshold) {
        long minutes = threshold.toMinutes();
        return minutes % 60 == 0 ? (minutes / 60) + "시간" : minutes + "분";
    }
}
