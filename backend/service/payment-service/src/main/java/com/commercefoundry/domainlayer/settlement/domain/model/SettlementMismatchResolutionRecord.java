package com.commercefoundry.domainlayer.settlement.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.Objects;

/**
 * 불일치를 운영자가 직접 닫은 기록 한 건 (#219 PR3b) — <b>해소할 때마다 한 행을 더하고(append-only) 고치거나 지우지 않는다.</b>
 * 불일치 행({@link SettlementMismatch})은 재대사가 금액을 바꿔 다시 열면 {@code resolvedBy} · {@code resolutionNote} 를 비우지만, 이 기록은 그대로라
 * 같은 불일치를 여러 번 닫았다 열었어도 누가 · 언제 · 어떤 금액을 보고 · 어떤 사유로 닫았는지가 남는다. 조회 API 는 후속이다(지금은 DB 로 본다).
 *
 * @param id 아이디 (Snowflake)
 * @param mismatchId 닫은 불일치 아이디 (FK: settlement_mismatch.id — 물리 FK 는 두지 않는다)
 * @param resolvedBy 닫은 관리자 회원 아이디
 * @param note 운영자가 적은 사유. 자유 입력이라 주문번호 · 개인정보가 섞일 수 있어 로그 · {@link #toString()} 에 쓰지 않는다
 * @param expectedAmount 운영자가 본 우리 기록 쪽 금액 (최소 화폐 단위)
 * @param actualAmount 운영자가 본 PG 쪽 금액 (최소 화폐 단위, 음수일 수 있다)
 * @param currency 통화
 * @param resolvedAt 닫은 시각
 */
public record SettlementMismatchResolutionRecord(
    long id, long mismatchId, long resolvedBy, String note, long expectedAmount, long actualAmount, CurrencyCode currency, Instant resolvedAt
) {

    public SettlementMismatchResolutionRecord {
        Objects.requireNonNull(note, "note");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(resolvedAt, "resolvedAt");
        if (note.isBlank() || note.length() > SettlementMismatch.RESOLUTION_NOTE_MAX_LENGTH) {
            throw new IllegalArgumentException("해소 사유는 비어 있지 않고 " + SettlementMismatch.RESOLUTION_NOTE_MAX_LENGTH + "자 이하여야 합니다");
        }
    }

    /**
     * 방금 직접 닫은 불일치({@link SettlementMismatch#resolveManually})에서 기록을 만든다 — 불일치 행과 기록이 같은 값을 보게 한다.
     *
     * @throws IllegalArgumentException 직접 해소(MANUAL)한 불일치가 아닐 때
     */
    public static SettlementMismatchResolutionRecord of(long id, SettlementMismatch resolved) {
        Objects.requireNonNull(resolved, "resolved");
        if (resolved.resolution() != SettlementMismatchResolution.MANUAL) {
            throw new IllegalArgumentException("직접 해소(MANUAL)한 불일치만 해소 이력으로 남길 수 있습니다");
        }
        return new SettlementMismatchResolutionRecord(id, resolved.id(), resolved.resolvedBy(), resolved.resolutionNote(), resolved.expectedAmount(),
            resolved.actualAmount(), resolved.currency(), resolved.resolvedAt());
    }

    /** 해소 사유 원문을 로그에 남기지 않는다. */
    @Override
    public String toString() {
        return "SettlementMismatchResolutionRecord[id=%d, mismatchId=%d, resolvedBy=%d, expectedAmount=%d, actualAmount=%d, currency=%s, resolvedAt=%s]"
            .formatted(id, mismatchId, resolvedBy, expectedAmount, actualAmount, currency, resolvedAt);
    }
}
