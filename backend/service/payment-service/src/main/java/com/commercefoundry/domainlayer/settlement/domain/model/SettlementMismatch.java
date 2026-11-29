package com.commercefoundry.domainlayer.settlement.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/**
 * 정산 대사 불일치 하나 (#219). (결제키, 종류)마다 한 행이다 — 같은 날짜 · 다른 날짜의 재대사가 같은 불일치를 다시 찾아도 행이 늘지 않는다.
 * 상태는 아래 표의 도메인 메서드로만 바뀐다(setter 가 없다).
 *
 * <table>
 *   <caption>허용 전이 (표 밖은 {@link SettlementTransitionException})</caption>
 *   <tr><th>현재</th><th>메서드</th><th>다음</th></tr>
 *   <tr><td>(없음)</td><td>{@link #open}</td><td>OPEN</td></tr>
 *   <tr><td>OPEN · RESOLVED(AUTO_CLEARED)</td><td>{@link #redetect}</td><td>OPEN (금액 · 발견 시각만 바뀐다, RESOLVED 면 다시 연다)</td></tr>
 *   <tr><td>RESOLVED(MANUAL), 금액이 해소 때와 다름</td><td>{@link #redetect}</td><td>OPEN (다시 연다 — 해소한 관리자 · 사유는 비운다)</td></tr>
 *   <tr><td>RESOLVED(MANUAL), 금액이 해소 때와 같음</td><td>{@link #redetect}</td><td>그대로 (자기 자신 — {@link #keepsManualResolution})</td></tr>
 *   <tr><td>OPEN</td><td>{@link #autoClear}</td><td>RESOLVED (AUTO_CLEARED)</td></tr>
 *   <tr><td>OPEN</td><td>{@link #resolveManually}</td><td>RESOLVED (MANUAL — 해소한 관리자 · 사유를 남긴다)</td></tr>
 * </table>
 *
 * <p>운영자가 직접 닫으면(MANUAL) 같은 기대 · 실제 금액이 다시 나와도 다시 열지 않는다(사람이 그 금액을 보고 닫았다). 금액이 바뀌면 새 사실이라 다시 연다.
 * 다시 열 때 이 행의 {@code resolvedBy} · {@code resolutionNote} 는 비워지지만 해소 이력은 {@link SettlementMismatchResolutionRecord} 에 남아 있다
 * (해소할 때마다 한 행, 지우지 않는다) — 누가 · 언제 · 어떤 사유로 닫았는지가 재오픈으로 사라지지 않는다.
 *
 * @param id 아이디 (Snowflake)
 * @param soldDate 처음 발견한 대사의 매출일 — 다시 발견해도 바뀌지 않는다
 * @param paymentKey PG 결제키. 로그 · {@link #toString()} 에는 앞 8자만 남긴다
 * @param paymentId 결제 시도 아이디 — 결제 기록 누락(MISSING_IN_LEDGER)이면 null
 * @param type 종류
 * @param status 처리 상태
 * @param resolution 닫은 방법 — OPEN 이면 null
 * @param expectedAmount 우리 기록 쪽 금액
 * @param actualAmount PG 쪽 금액
 * @param currency 통화
 * @param detectedAt 마지막으로 발견한 시각
 * @param resolvedAt 닫은 시각 — OPEN 이면 null
 * @param resolvedBy 직접 닫은 관리자 회원 아이디 — resolution 이 MANUAL 일 때만 있다
 * @param resolutionNote 직접 닫은 운영자가 적은 사유 — resolution 이 MANUAL 일 때만 있다. 자유 입력이라 주문번호 · 개인정보가 섞일 수 있어 로그 · {@link #toString()} 에 쓰지 않는다
 * @param version 낙관적 락 버전. 아직 저장하지 않았으면 null
 */
public record SettlementMismatch(
    long id, LocalDate soldDate, String paymentKey, Long paymentId, SettlementMismatchType type, SettlementMismatchStatus status,
    SettlementMismatchResolution resolution, long expectedAmount, long actualAmount, CurrencyCode currency, Instant detectedAt, Instant resolvedAt,
    Long resolvedBy, String resolutionNote, Long version
) {

    /** 해소 사유 최대 길이(글자 수). 칼럼 길이 · 요청 검증({@code SettlementMismatchResolveRequest})과 같다. */
    public static final int RESOLUTION_NOTE_MAX_LENGTH = 500;

    public SettlementMismatch {
        Objects.requireNonNull(soldDate, "soldDate");
        Objects.requireNonNull(paymentKey, "paymentKey");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(detectedAt, "detectedAt");
        if ((type == SettlementMismatchType.MISSING_IN_LEDGER) != (paymentId == null)) {
            throw new IllegalArgumentException("결제 기록 누락에만 결제 아이디가 없습니다");
        }
        boolean open = status == SettlementMismatchStatus.OPEN;
        if (open != (resolution == null) || open != (resolvedAt == null)) {
            throw new IllegalArgumentException("미해결이면 해결 방법 · 시각이 없고, 해결이면 둘 다 있어야 합니다");
        }
        boolean manual = resolution == SettlementMismatchResolution.MANUAL;
        if (manual != (resolvedBy != null) || manual != (resolutionNote != null)) {
            throw new IllegalArgumentException("직접 해소(MANUAL)에만 해소한 관리자 · 사유가 있고, 직접 해소면 둘 다 있어야 합니다");
        }
        if (manual && (resolutionNote.isBlank() || resolutionNote.length() > RESOLUTION_NOTE_MAX_LENGTH)) {
            throw new IllegalArgumentException("해소 사유는 비어 있지 않고 " + RESOLUTION_NOTE_MAX_LENGTH + "자 이하여야 합니다");
        }
    }

    /** 처음 찾은 불일치. */
    public static SettlementMismatch open(long id, LocalDate soldDate, SettlementDetection detection, CurrencyCode currency, Instant now) {
        Objects.requireNonNull(detection, "detection");
        return new SettlementMismatch(id, soldDate, detection.paymentKey(), detection.paymentId(), detection.type(), SettlementMismatchStatus.OPEN, null,
            detection.expectedAmount(), detection.actualAmount(), currency, now, null, null, null, null);
    }

    /**
     * 다시 찾았다 — 금액 · 발견 시각을 바꾸고, 닫혀 있었으면 다시 연다. 다만 운영자가 직접 닫은 불일치({@link #keepsManualResolution})는 금액이 그대로면
     * 바꾸는 것이 없어 <b>자기 자신</b>을 돌려준다(저장 · 알림 대상이 아니다). 다시 열면 해소한 관리자 · 사유는 비운다 — 이력은 해소 이력 표에 남아 있다.
     */
    public SettlementMismatch redetect(SettlementDetection detection, Instant now) {
        Objects.requireNonNull(detection, "detection");
        if (!detection.paymentKey().equals(paymentKey) || detection.type() != type) {
            throw new IllegalArgumentException("다른 결제키 · 종류의 판정입니다");
        }
        if (keepsManualResolution(detection)) {
            return this;
        }
        return new SettlementMismatch(id, soldDate, paymentKey, paymentId, type, SettlementMismatchStatus.OPEN, null,
            detection.expectedAmount(), detection.actualAmount(), currency, now, null, null, null, version);
    }

    /**
     * 이 판정이 운영자가 직접 닫은 그 금액(기대 · 실제)과 같은가 — 같으면 다시 열지 않고 닫힌 채로 둔다. 이 행이 직접 해소가 아니거나, 다른 결제키 · 종류의 판정이거나,
     * 금액이 하나라도 다르면 false 다. 직접 해소한 행은 재대사가 바꾸지 않으므로 이 금액은 해소할 때의 값 그대로다.
     */
    public boolean keepsManualResolution(SettlementDetection detection) {
        Objects.requireNonNull(detection, "detection");
        return resolution == SettlementMismatchResolution.MANUAL
            && detection.paymentKey().equals(paymentKey) && detection.type() == type
            && detection.expectedAmount() == expectedAmount && detection.actualAmount() == actualAmount;
    }

    /**
     * 다시 대사했을 때 더는 어긋나지 않는다.
     *
     * @throws SettlementTransitionException OPEN 이 아닐 때
     */
    public SettlementMismatch autoClear(Instant now) {
        Objects.requireNonNull(now, "now");
        if (status != SettlementMismatchStatus.OPEN) {
            throw new SettlementTransitionException(status, "autoClear");
        }
        return new SettlementMismatch(id, soldDate, paymentKey, paymentId, type, SettlementMismatchStatus.RESOLVED,
            SettlementMismatchResolution.AUTO_CLEARED, expectedAmount, actualAmount, currency, detectedAt, now, null, null, version);
    }

    /**
     * 운영자가 확인하고 직접 닫는다. 금액 · 발견 시각은 그대로 둔다 — 운영자가 본 금액이 이후 재대사와 비교할 기준이다.
     *
     * @param adminMemberId 닫은 관리자 회원 아이디
     * @param note 운영자가 적은 사유. 앞뒤 공백은 제거하며 비어 있거나 {@value #RESOLUTION_NOTE_MAX_LENGTH}자를 넘으면 {@link IllegalArgumentException}(요청 검증이 먼저 막는다)
     * @throws SettlementTransitionException OPEN 이 아닐 때 (이미 닫혔다)
     */
    public SettlementMismatch resolveManually(long adminMemberId, String note, Instant now) {
        Objects.requireNonNull(note, "note");
        Objects.requireNonNull(now, "now");
        if (status != SettlementMismatchStatus.OPEN) {
            throw new SettlementTransitionException(status, "resolveManually");
        }
        return new SettlementMismatch(id, soldDate, paymentKey, paymentId, type, SettlementMismatchStatus.RESOLVED, SettlementMismatchResolution.MANUAL,
            expectedAmount, actualAmount, currency, detectedAt, now, adminMemberId, note.strip(), version);
    }

    public boolean isOpen() {
        return status == SettlementMismatchStatus.OPEN;
    }

    /** 결제키 전체 · 해소 사유 원문을 로그에 남기지 않는다 ({@code coding-conventions.md} §8). 사유는 자유 입력이라 주문번호 · 개인정보가 섞일 수 있다. */
    @Override
    public String toString() {
        return "SettlementMismatch[id=%d, soldDate=%s, paymentKey=%s, paymentId=%s, type=%s, status=%s, resolution=%s, resolvedBy=%s, version=%s]".formatted(
            id, soldDate, PgSettlementItem.maskPaymentKey(paymentKey), paymentId, type, status, resolution, resolvedBy, version);
    }
}
