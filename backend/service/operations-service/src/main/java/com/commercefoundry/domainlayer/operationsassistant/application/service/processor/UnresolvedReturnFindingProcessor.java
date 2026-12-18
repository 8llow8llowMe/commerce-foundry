package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingFilteredWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidatePage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 미처리 반품 탐지 규칙 (#224 P2, {@link AssistantFindingType#UNRESOLVED_RETURN}). 원천 행 → 탐지 항목(단계 · 심각도) 판정과 알림 내용을 정한다.
 * 원격 호출 · 저장은 하지 않는다 — 원천 조회는 {@link UnresolvedReturnSourceProcessor}, 수신자(notification)는 스캔 Facade, 저장은 {@link AssistantFindingStateProcessor} 다.
 *
 * <p>단계는 처리가 멈춘 정도다. 같은 반품이 더 높은 단계로 바뀌면 같은 회차에서도 다시 알린다(알린 단계 &lt; 지금 단계).
 * <ul>
 *   <li>1 · WARNING — 접수(REQUESTED) 뒤 {@code requested-threshold} 가 지났다(운영자 승인 · 거절 대기).</li>
 *   <li>2 · WARNING — 승인 뒤 {@code pending-threshold} 가 지나도록 환불(APPROVED) · 재고 복원(REFUNDED)이 끝나지 않았다. 원천에 환불 시각이 없어 둘 다 승인 시각으로 잰다.</li>
 *   <li>3 · CRITICAL — 환불 · 재고 복원이 종결 실패했다(REFUND_FAILED · RESTORATION_FAILED). 기준 시간 없이 바로 알린다.</li>
 * </ul>
 * 탐지 결과의 기준 시각({@code occurred_at})은 단계와 무관하게 반품 접수 시각이다 — 원천 범위 · 조회 창 · 만료가 접수 시각 축이기 때문이다.
 * 알림 제목 · 링크에는 건수 · 기준 시간 · 고정 화면 경로만 둔다 — 클레임 아이디 · 주문번호 · 고객 정보 · 금액을 넣지 않는다.
 */
@Component
@RequiredArgsConstructor
public class UnresolvedReturnFindingProcessor {

    /** 알림 출처 종류. 수신자마다 새 아이디를 쓰므로 클레임 아이디가 알림 행에 남지 않는다. */
    public static final String SOURCE_TYPE = "ASSISTANT_UNRESOLVED_RETURN";
    /** 어드민 반품 클레임 목록(고정 경로, 콘솔 {@code /claims?type=RETURN} — 화면 권한 ORDER_READ). */
    public static final String LINK_PATH = "/admin/claims?type=RETURN";
    /** 원천(order)을 읽지 못한 스캔의 사유 코드. 원격 본문 · 예외 원문을 사유로 남기지 않는다. */
    public static final String SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";
    /**
     * 창 끝을 관측 시각보다 앞당기는 양. 원천은 컷오프가 원천 서버의 현재 시각을 넘으면 400 으로 거절하므로 인스턴스 간 시계 차를 흡수한다.
     * 종결 실패는 접수 뒤 이만큼 지난 첫 스캔에서 보인다.
     */
    public static final Duration SOURCE_CUTOFF_MARGIN = Duration.ofMinutes(1);

    static final int REQUESTED_STAGE = 1;
    static final int PENDING_STAGE = 2;
    static final int FAILED_STAGE = 3;

    private static final AssistantFindingType TYPE = AssistantFindingType.UNRESOLVED_RETURN;

    private final AssistantFindingProperties properties;
    private final Clock clock;

    public boolean enabled() {
        return properties.unresolvedReturn().enabled();
    }

    /** 지금(원천을 읽기 시작하는 로컬 시각) 시작하는 순회. 창은 접수 시각 {@code [지금 − 1분 − 조회 기간, 지금 − 1분)}. */
    public AssistantFindingFilteredWalk startWalk() {
        var settings = properties.unresolvedReturn();
        return AssistantFindingFilteredWalk.start(TYPE, clock.instant(), SOURCE_CUTOFF_MARGIN, settings.lookback(), settings.pageSize(), settings.maxPages());
    }

    /**
     * 원천 한 쪽을 순회에 반영한다. 원천 행은 모두(앞 쪽과 겹친 행 포함) 커서 · 겹침 판정에 쓰고, 그중 관측 시작 기준으로 기준 시간이 지난 행만 탐지 항목이 된다.
     *
     * @return 다음 쪽을 더 읽어야 하면 true
     */
    public boolean accept(AssistantFindingFilteredWalk walk, UnresolvedReturnCandidatePage page) {
        Objects.requireNonNull(walk, "walk");
        Objects.requireNonNull(page, "page");
        if (walk.type() != TYPE) {
            throw new IllegalArgumentException("walk");
        }
        var rows = page.candidates().stream().map(candidate -> row(candidate, walk.observedAt())).toList();
        return walk.accept(rows, page.lastRequestedAt(), page.truncated());
    }

    /** 반영 결과로 보낼 알림({@link AssistantFindingAlert#plan}). 대기 중 종결 실패가 있으면 그 건수를 함께 싣고 심각도는 CRITICAL 이 된다. */
    public Optional<AssistantFindingAlert> alert(AssistantFindingRecordResult result) {
        Objects.requireNonNull(result, "result");
        var settings = properties.unresolvedReturn();
        var requested = AssistantFindingAlert.thresholdText(settings.requestedThreshold());
        var pendingThreshold = AssistantFindingAlert.thresholdText(settings.pendingThreshold());
        return AssistantFindingAlert.plan(result, settings.reminderInterval(), clock.instant(), AssistantFinding.Severity.WARNING,
            pending -> newTitle(pending, requested, pendingThreshold),
            open -> "끝나지 않은 반품 %d건이 아직 남아 있습니다. 반품 클레임을 확인해 주세요.".formatted(open),
            LINK_PATH, SOURCE_TYPE);
    }

    private static String newTitle(List<AssistantFinding> pending, String requested, String pendingThreshold) {
        long failed = pending.stream().filter(finding -> finding.stage() >= FAILED_STAGE).count();
        if (failed == 0) {
            return "접수 후 %s · 승인 후 %s이 지나도록 끝나지 않은 반품 %d건을 새로 확인했습니다. 반품 클레임을 확인해 주세요."
                .formatted(requested, pendingThreshold, pending.size());
        }
        return "끝나지 않았거나 환불 · 재고 복원에 실패한 반품 %d건(실패 %d건)을 새로 확인했습니다. 반품 클레임을 확인해 주세요.".formatted(pending.size(), failed);
    }

    private AssistantFindingFilteredWalk.Row row(UnresolvedReturnCandidate candidate, Instant observedAt) {
        var settings = properties.unresolvedReturn();
        return switch (candidate.status()) {
            case REQUESTED -> due(candidate, candidate.requestedAt(), settings.requestedThreshold(), observedAt, REQUESTED_STAGE, AssistantFinding.Severity.WARNING);
            // 승인 시각이 없는 승인 후 상태는 계약상 드물다 — 더 이른 접수 시각으로 재서 놓치지 않는 쪽을 택한다.
            case APPROVED, REFUNDED -> due(candidate, candidate.approvedAt() != null ? candidate.approvedAt() : candidate.requestedAt(),
                settings.pendingThreshold(), observedAt, PENDING_STAGE, AssistantFinding.Severity.WARNING);
            case REFUND_FAILED, RESTORATION_FAILED -> AssistantFindingFilteredWalk.Row.of(
                new AssistantFindingObservation.Item(candidate.claimId(), candidate.requestedAt(), FAILED_STAGE, AssistantFinding.Severity.CRITICAL));
        };
    }

    private static AssistantFindingFilteredWalk.Row due(
        UnresolvedReturnCandidate candidate, Instant since, Duration threshold, Instant observedAt, int stage, AssistantFinding.Severity severity
    ) {
        if (since.plus(threshold).isAfter(observedAt)) {
            return AssistantFindingFilteredWalk.Row.notYetDue(candidate.claimId(), candidate.requestedAt());
        }
        return AssistantFindingFilteredWalk.Row.of(new AssistantFindingObservation.Item(candidate.claimId(), candidate.requestedAt(), stage, severity));
    }
}
