package com.commercefoundry.domainlayer.settlement.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Objects;

/**
 * PG 매출일 하루 · 한 통화의 정산 요약 (#219). (매출일, 통화)마다 한 행이고 같은 날짜를 다시 돌리면 같은 행을 바꾼다. 상태는 아래 표의 도메인 메서드로만 바뀐다(setter 가 없다).
 *
 * <p>실행 하나가 PG 를 부르기 전에 이 행을 잡는다({@link #claim} — 실행 아이디 · 시작 시각을 남기고 COLLECTING). 그 뒤의 전이는 모두 그 실행 아이디가 맞아야 한다 —
 * 리스가 끝나 다른 실행이 다시 잡은 뒤에 늦게 끝난 실행이 새 요약을 덮거나, 늦게 실패한 실행이 대사 완료를 실패로 되돌리지 못하게.
 *
 * <table>
 *   <caption>허용 전이 (표 밖 · 실행 아이디 불일치는 {@link SettlementTransitionException})</caption>
 *   <tr><th>현재</th><th>메서드</th><th>다음</th></tr>
 *   <tr><td>(없음)</td><td>{@link #claimed}</td><td>COLLECTING (요약 칸 0)</td></tr>
 *   <tr><td>COLLECTED · RECONCILED · FAILED · 리스가 끝난 COLLECTING</td><td>{@link #claim}</td><td>COLLECTING (새 실행, 요약 칸 그대로)</td></tr>
 *   <tr><td>COLLECTING (같은 실행)</td><td>{@link #collected}</td><td>COLLECTED (요약 칸을 이번 수집 값으로)</td></tr>
 *   <tr><td>COLLECTED (같은 실행)</td><td>{@link #reconcile}</td><td>RECONCILED</td></tr>
 *   <tr><td>COLLECTING · COLLECTED (같은 실행)</td><td>{@link #fail}</td><td>FAILED (요약 칸 그대로)</td></tr>
 * </table>
 *
 * <p>리스 안의 COLLECTING 을 다시 잡으려 하면 거절한다 — 다른 실행이 아직 PG 를 읽고 있다. 리스가 끝난 COLLECTING 은 끝을 기록하지 못하고 죽은 실행으로 보고 넘겨받는다.
 * 대사는 같은 실행이 수집한 COLLECTED 에서만 한다 — 그 사이 다른 실행이 잡았거나 실패로 바꿨으면 이 실행의 수집 결과가 아니라서다.
 *
 * @param id 아이디 (Snowflake)
 * @param soldDate PG 매출일 (KST)
 * @param itemCount 마지막 수집의 거래 수 ({@link #currency} 거래만)
 * @param pgAmountTotal 마지막 수집의 거래 금액 합 — 승인 +, 취소 −
 * @param feeTotal 마지막 수집의 수수료 합
 * @param payOutTotal 마지막 수집의 지급 금액 합
 * @param currency 요약 통화 — 지금은 KRW 만이다(USD 는 #738)
 * @param mismatchCount 마지막 대사가 본 결제들의 미해결(OPEN) 불일치 수
 * @param collectedAt 마지막 수집 성공 시각. 한 번도 수집하지 못했으면 null
 * @param reconciledAt 마지막 대사 시각. 한 번도 대사하지 않았으면 null
 * @param runId 이 행을 마지막으로 잡은 실행 아이디. COLLECTING 이면 반드시 있다
 * @param runStartedAt 그 실행이 잡은 시각 — 리스 기준. {@link #runId} 와 함께 있거나 함께 없다
 * @param version 낙관적 락 버전. 아직 저장하지 않았으면 null
 */
public record SettlementDay(
    long id, LocalDate soldDate, SettlementDayStatus status, int itemCount, long pgAmountTotal, long feeTotal, long payOutTotal, CurrencyCode currency,
    int mismatchCount, Instant collectedAt, Instant reconciledAt, Long runId, Instant runStartedAt, Long version
) {

    /**
     * 기본 리스 15분. 정산 수집 어댑터가 PG 수집 전체를 10분 안에 끊는다(#219 — 넘으면 수집 실패) — 리스가 그보다 길어야 아직 PG 를 읽는 정상 실행을
     * 다른 실행이 넘겨받지 않는다. 남는 5분은 수집 결과 저장 트랜잭션 · 인스턴스 간 시계 차이 몫이다.
     */
    public static final Duration DEFAULT_CLAIM_LEASE = Duration.ofMinutes(15);

    private static final EnumSet<SettlementDayStatus> FAILABLE = EnumSet.of(SettlementDayStatus.COLLECTING, SettlementDayStatus.COLLECTED);

    public SettlementDay {
        Objects.requireNonNull(soldDate, "soldDate");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(currency, "currency");
        if (itemCount < 0 || mismatchCount < 0) {
            throw new IllegalArgumentException("거래 수 · 불일치 수는 음수일 수 없습니다");
        }
        if ((runId == null) != (runStartedAt == null)) {
            throw new IllegalArgumentException("실행 아이디와 실행 시작 시각은 함께 있거나 함께 없어야 합니다");
        }
        if (status == SettlementDayStatus.COLLECTING && runId == null) {
            throw new IllegalArgumentException("수집 중에는 실행 아이디가 있어야 합니다");
        }
        if (status == SettlementDayStatus.COLLECTED && collectedAt == null) {
            throw new IllegalArgumentException("수집 완료에는 수집 시각이 있어야 합니다");
        }
        if (status == SettlementDayStatus.RECONCILED && (collectedAt == null || reconciledAt == null)) {
            throw new IllegalArgumentException("대사 완료에는 수집 · 대사 시각이 있어야 합니다");
        }
    }

    /** 처음 잡는 매출일 — 아직 수집 결과가 없어 요약 칸은 0, 수집 · 대사 시각은 비어 있다. */
    public static SettlementDay claimed(long id, LocalDate soldDate, CurrencyCode currency, long runId, Instant now) {
        Objects.requireNonNull(now, "now");
        return new SettlementDay(id, soldDate, SettlementDayStatus.COLLECTING, 0, 0, 0, 0, currency, 0, null, null, runId, now, null);
    }

    /**
     * 이 실행이 매출일을 잡는다 — PG 를 부르기 전에 한다. 요약 칸 · 불일치 수 · 수집 · 대사 시각은 이 실행이 바꿀 때까지 그대로다.
     *
     * @param lease 다른 실행의 COLLECTING 을 진행 중으로 보는 시간 (양수, 보통 {@link #DEFAULT_CLAIM_LEASE})
     * @throws SettlementTransitionException COLLECTING 이 아직 리스 안일 때 ({@code now < runStartedAt + lease})
     */
    public SettlementDay claim(long runId, Instant now, Duration lease) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(lease, "lease");
        if (lease.isNegative() || lease.isZero()) {
            throw new IllegalArgumentException("리스는 양수여야 합니다");
        }
        if (status == SettlementDayStatus.COLLECTING && now.isBefore(runStartedAt.plus(lease))) {
            throw new SettlementTransitionException(status, "claim");
        }
        return new SettlementDay(id, soldDate, SettlementDayStatus.COLLECTING, itemCount, pgAmountTotal, feeTotal, payOutTotal, currency,
            mismatchCount, collectedAt, reconciledAt, runId, now, version);
    }

    /**
     * 이 실행의 수집을 마쳤다 — 요약 칸을 이번 수집 값으로 바꾼다. 불일치 수 · 대사 시각은 이 실행의 대사가 바꿀 때까지 그대로다.
     *
     * @throws SettlementTransitionException COLLECTING 이 아니거나 다른 실행이 잡은 행일 때
     * @throws IllegalArgumentException 요약 통화가 이 행의 통화와 다를 때
     */
    public SettlementDay collected(long runId, SettlementCollectionSummary summary, Instant now) {
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(now, "now");
        requireOwnedBy(runId, "collected", EnumSet.of(SettlementDayStatus.COLLECTING));
        if (summary.currency() != currency) {
            throw new IllegalArgumentException("요약 통화가 다릅니다");
        }
        return new SettlementDay(id, soldDate, SettlementDayStatus.COLLECTED, summary.itemCount(), summary.pgAmountTotal(), summary.feeTotal(),
            summary.payOutTotal(), currency, mismatchCount, now, reconciledAt, this.runId, runStartedAt, version);
    }

    /**
     * 이 실행의 대사를 마쳤다.
     *
     * @param openMismatchCount 이번 대사가 본 결제들의 미해결 불일치 수
     * @throws SettlementTransitionException COLLECTED 가 아니거나 다른 실행이 잡은 행일 때
     */
    public SettlementDay reconcile(long runId, int openMismatchCount, Instant now) {
        Objects.requireNonNull(now, "now");
        requireOwnedBy(runId, "reconcile", EnumSet.of(SettlementDayStatus.COLLECTED));
        return new SettlementDay(id, soldDate, SettlementDayStatus.RECONCILED, itemCount, pgAmountTotal, feeTotal, payOutTotal, currency,
            openMismatchCount, collectedAt, now, this.runId, runStartedAt, version);
    }

    /**
     * 이 실행이 수집 · 대사를 마치지 못했다. 요약 칸은 마지막 성공 값 그대로 둔다. 대사 완료(RECONCILED) · 실패(FAILED)에서는 부르지 않는다 —
     * 늦게 실패한 실행이 다른 실행의 결과를 실패로 바꾸지 못하게.
     *
     * @throws SettlementTransitionException COLLECTING · COLLECTED 가 아니거나 다른 실행이 잡은 행일 때
     */
    public SettlementDay fail(long runId) {
        requireOwnedBy(runId, "fail", FAILABLE);
        return new SettlementDay(id, soldDate, SettlementDayStatus.FAILED, itemCount, pgAmountTotal, feeTotal, payOutTotal, currency,
            mismatchCount, collectedAt, reconciledAt, this.runId, runStartedAt, version);
    }

    private void requireOwnedBy(long runId, String action, EnumSet<SettlementDayStatus> allowed) {
        if (!allowed.contains(status) || this.runId == null || this.runId != runId) {
            throw new SettlementTransitionException(status, action);
        }
    }
}
