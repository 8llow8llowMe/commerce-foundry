package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingFilteredWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidatePage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 결제 결과 미확정(UNKNOWN) 장기 체류 탐지 규칙 (#224 P3-1 PR-C, {@link AssistantFindingType#PAYMENT_UNKNOWN_STUCK}). 원천 행 → 탐지 항목(단계 · 심각도)을 판정한다.
 * 원격 호출 · 저장은 하지 않는다 — 원천 조회는 {@link PaymentUnknownSourceProcessor}, 저장은 {@link AssistantFindingStateProcessor} 다.
 * <ul>
 *   <li>2 · CRITICAL — 사유가 수동 검토({@code MANUAL_REVIEW})다. 자동 재조회가 멈춘 결제라 기준 시간 없이 바로 탐지한다.</li>
 *   <li>1 · WARNING — 그 밖의 사유이고 마지막 승인 요청 시작 시각이 관측 시작 − {@code threshold} 이하다(경계 포함).</li>
 *   <li>아직 기준 전이면 탐지 항목이 아니다 — 순회의 커서 · 겹침 판정에만 쓴다({@link AssistantFindingFilteredWalk}).</li>
 * </ul>
 * 탐지 결과의 기준 시각({@code occurred_at})은 승인 요청 시작 시각이다 — 원천 범위 · 조회 창 · 만료가 그 시각 축이기 때문이다.
 *
 * <p><b>알림이 없는 목록 전용 종류다</b>({@link #alert} 는 늘 비어 있다). 결제 UNKNOWN 은 notification 의 결제 이상 알림(ADMIN · OWNER)이 이미 알리므로
 * 같은 사건을 두 번 알리지 않는다. 수신자를 묻지 않고 알린 단계는 늘 null 이다. 결제 아이디는 PG 주문번호와 같은 값이라 이 클래스는 로그를 남기지 않는다.
 */
@Component
@RequiredArgsConstructor
public class PaymentUnknownStuckFindingProcessor {

    /** 원천(payment)을 읽지 못한 스캔의 사유 코드. 원격 본문 · 예외 원문을 사유로 남기지 않는다. */
    public static final String SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";
    /**
     * 창 끝을 관측 시각보다 앞당기는 양. 원천은 컷오프가 원천 서버의 현재 시각을 넘으면 400 으로 거절하므로 인스턴스 간 시계 차를 흡수한다(미처리 반품과 같다).
     * 기준 시간 판정과는 따로다 — 수동 검토는 승인 요청 뒤 이만큼 지난 첫 스캔에서 보인다.
     */
    public static final Duration SOURCE_CUTOFF_MARGIN = Duration.ofMinutes(1);
    /** 원천 한 쪽(계약 상한). */
    static final int PAGE_SIZE = AssistantFindingProperties.MAX_PAGE_SIZE;
    /** 쪽 수 상한 — 쪽 크기 × 쪽 수 = 500 으로 다른 종류의 기본값과 같다(저장 트랜잭션 상한 1,000 이하). */
    static final int MAX_PAGES = 10;

    static final int STUCK_STAGE = 1;
    static final int MANUAL_REVIEW_STAGE = 2;

    private static final AssistantFindingType TYPE = AssistantFindingType.PAYMENT_UNKNOWN_STUCK;

    private final AssistantFindingProperties properties;
    private final Clock clock;

    /** 지금(원천을 읽기 시작하는 로컬 시각) 시작하는 순회. 창은 승인 요청 시작 시각 {@code [지금 − 1분 − 조회 기간, 지금 − 1분)}. */
    public AssistantFindingFilteredWalk startWalk() {
        var settings = properties.paymentUnknownStuck();
        return AssistantFindingFilteredWalk.start(TYPE, clock.instant(), SOURCE_CUTOFF_MARGIN, settings.lookback(), PAGE_SIZE, MAX_PAGES);
    }

    /**
     * 원천 한 쪽을 순회에 반영한다. 원천 행은 모두(앞 쪽과 겹친 행 포함) 커서 · 겹침 판정에 쓰고, 그중 판정을 통과한 행만 탐지 항목이 된다.
     *
     * @return 다음 쪽을 더 읽어야 하면 true
     */
    public boolean accept(AssistantFindingFilteredWalk walk, PaymentUnknownCandidatePage page) {
        Objects.requireNonNull(walk, "walk");
        Objects.requireNonNull(page, "page");
        if (walk.type() != TYPE) {
            throw new IllegalArgumentException("walk");
        }
        var threshold = properties.paymentUnknownStuck().threshold();
        var rows = page.candidates().stream().map(candidate -> row(candidate, walk.observedAt(), threshold)).toList();
        return walk.accept(rows, page.lastApprovalStartedAt(), page.truncated());
    }

    /** 목록 전용 종류라 알림을 만들지 않는다 — 결제 UNKNOWN 은 결제 이상 알림이 이미 알린다(중복 알림 방지). */
    public Optional<AssistantFindingAlert> alert(AssistantFindingRecordResult result) {
        Objects.requireNonNull(result, "result");
        return Optional.empty();
    }

    static AssistantFindingFilteredWalk.Row row(PaymentUnknownCandidate candidate, Instant observedAt, Duration threshold) {
        var startedAt = candidate.approvalStartedAt();
        return switch (candidate.unknownReason()) {
            case MANUAL_REVIEW -> AssistantFindingFilteredWalk.Row.of(
                new AssistantFindingObservation.Item(candidate.paymentId(), startedAt, MANUAL_REVIEW_STAGE, AssistantFinding.Severity.CRITICAL));
            case TIMEOUT, SERVER_ERROR, ALREADY_PROCESSED, CONTRACT, APPROVAL_MISMATCH, STALE_IN_PROGRESS -> startedAt.plus(threshold).isAfter(observedAt)
                ? AssistantFindingFilteredWalk.Row.notYetDue(candidate.paymentId(), startedAt)
                : AssistantFindingFilteredWalk.Row.of(
                    new AssistantFindingObservation.Item(candidate.paymentId(), startedAt, STUCK_STAGE, AssistantFinding.Severity.WARNING));
        };
    }
}
