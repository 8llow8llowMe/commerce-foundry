package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.fulfillmentevidence.domain.model.OverdueFulfillmentCandidatePage;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingSourceWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 미출고 주문 탐지 규칙 (#224 P1-3, {@link AssistantFindingType#OVERDUE_FULFILLMENT}). 원천 순회 상태 · 원천 행 → 탐지 항목 변환 · 알림 내용을 정한다.
 * 원격 호출 · 저장은 하지 않는다 — 원천 조회(fulfillmentevidence) · 수신자(notification)는 스캔 Facade 가 부르고, 저장은 {@link AssistantFindingStateProcessor} 다.
 *
 * <p>알림 제목 · 링크에는 건수 · 기준 시간 · 고정 화면 경로만 둔다 — 주문 아이디 · 주문번호 · 고객 정보 · 금액을 넣지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OverdueFulfillmentFindingProcessor {

    /** 알림 출처 종류. 수신자마다 새 아이디를 쓰므로 원천 아이디가 알림 행에 남지 않는다. */
    public static final String SOURCE_TYPE = "ASSISTANT_OVERDUE_FULFILLMENT";
    /** 상품 준비중 주문 목록(고정 경로). */
    public static final String LINK_PATH = "/admin/orders?status=PREPARING";
    /** 원천(order)을 읽지 못한 스캔의 사유 코드. 원격 본문 · 예외 원문을 사유로 남기지 않는다. */
    public static final String SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";

    private static final AssistantFindingType TYPE = AssistantFindingType.OVERDUE_FULFILLMENT;
    /** 미출고는 단계 하나다 — 같은 주문은 한 회차에 한 번만 알린다. */
    private static final int STAGE = 1;
    private static final AssistantFinding.Severity SEVERITY = AssistantFinding.Severity.WARNING;

    private final AssistantFindingProperties properties;
    private final Clock clock;

    public boolean enabled() {
        return properties.overdueFulfillment().enabled();
    }

    /** 지금(원천을 읽기 시작하는 로컬 시각) 시작하는 순회. 창은 {@code [지금 − 기준 − 조회 기간, 지금 − 기준)}. */
    public AssistantFindingSourceWalk startWalk() {
        var settings = properties.overdueFulfillment();
        return AssistantFindingSourceWalk.start(TYPE, clock.instant(), settings.threshold(), settings.lookback(), settings.pageSize(), settings.maxPages());
    }

    /**
     * 원천 한 쪽을 순회에 반영한다. 원천 행은 모두(앞 쪽과 겹친 행 포함) 단계 1 · WARNING 항목으로 바꾸고, 원시 쪽의 마지막 승인 시각을 커서로 넘긴다.
     *
     * @return 다음 쪽을 더 읽어야 하면 true
     */
    public boolean accept(AssistantFindingSourceWalk walk, OverdueFulfillmentCandidatePage page) {
        Objects.requireNonNull(walk, "walk");
        Objects.requireNonNull(page, "page");
        if (walk.type() != TYPE) {
            throw new IllegalArgumentException("walk");
        }
        // 승인 근거 없는 출고 대기 주문은 원천이 후보로 주지 않아 탐지 결과가 될 수 없다 — 본 후보로 하는 해소 판정은 그대로 맞다.
        // 날짜 범위와 무관한 신호라 사각으로 두면 그런 주문 하나가 남는 동안 모든 결과가 해소되지 않으므로, 스캔마다 경고 로그 한 줄로만 남긴다.
        if (page.missingApprovalEvidence() && walk.pages() == 0) {
            log.warn("assistant_finding_source_gap type={} reason=missing_approval_evidence", TYPE);
        }
        var items = page.candidates().stream()
            .map(candidate -> new AssistantFindingObservation.Item(candidate.orderId(), candidate.approvedAt(), STAGE, SEVERITY))
            .toList();
        return walk.accept(items, page.lastApprovedAt(), page.truncated());
    }

    /**
     * 반영 결과로 보낼 알림을 정한다. 거부된 스캔은 보내지 않는다.
     * 알림 대기(새로 열렸거나 다시 열린 결과)가 있으면 그 건수로 알리고, 없으면 재알림 간격(기본 0 = 끔)이 지났고 OPEN 이 남았을 때만 남은 건수로 다시 알린다.
     */
    public Optional<Alert> alert(AssistantFindingRecordResult result) {
        Objects.requireNonNull(result, "result");
        if (!result.accepted()) {
            return Optional.empty();
        }
        var threshold = thresholdText(properties.overdueFulfillment().threshold());
        var pending = result.pendingAlerts();
        if (!pending.isEmpty()) {
            var severity = notificationSeverity(result.highestPendingSeverity().orElse(SEVERITY));
            var title = "결제 후 %s이 지나도록 출고되지 않은 주문 %d건을 새로 확인했습니다. 상품 준비중 주문을 확인해 주세요.".formatted(threshold, pending.size());
            return Optional.of(new Alert(NotificationKind.ANOMALY, severity, title, LINK_PATH, SOURCE_TYPE, pending));
        }
        if (!reminderDue(result)) {
            return Optional.empty();
        }
        var title = "결제 후 %s이 지나도록 출고되지 않은 주문 %d건이 아직 남아 있습니다. 상품 준비중 주문을 확인해 주세요.".formatted(threshold, result.openCount());
        return Optional.of(new Alert(NotificationKind.ANOMALY, notificationSeverity(SEVERITY), title, LINK_PATH, SOURCE_TYPE, List.of()));
    }

    private boolean reminderDue(AssistantFindingRecordResult result) {
        var settings = properties.overdueFulfillment();
        if (!settings.remindersEnabled() || result.openCount() == 0 || result.scan() == null) {
            return false;
        }
        Instant lastAlertAt = result.scan().lastAlertAt();
        return lastAlertAt == null || !lastAlertAt.plus(settings.reminderInterval()).isAfter(clock.instant().truncatedTo(ChronoUnit.MICROS));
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

    /**
     * 보낼 알림 한 건(수신자마다 같은 요약).
     *
     * @param alerted 같은 트랜잭션에서 {@code markAlerted} 에 넘길 결과(저장 뒤 버전). 재알림이면 비어 있다
     */
    public record Alert(
        NotificationKind kind, NotificationSeverity severity, String title, String linkPath, String sourceType, List<AssistantFinding> alerted
    ) {

        public Alert {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(severity, "severity");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(linkPath, "linkPath");
            Objects.requireNonNull(sourceType, "sourceType");
            alerted = List.copyOf(Objects.requireNonNull(alerted, "alerted"));
        }
    }
}
