package com.commercefoundry.domainlayer.settlementreconcile.application.port.out.query;

import java.time.LocalDate;
import java.util.Objects;

/**
 * payment 가 돌려준 PG 매출일 하루의 대사 결과에서 작업이 쓰는 칸만. 금액 · 결제키 · 거래 식별자는 받지 않는다.
 *
 * @param soldDate 대사한 PG 매출일 (KST)
 * @param itemCount 수집한 PG 정산 거래 수
 * @param mismatchCount 이번 대사가 본 결제들의 미해결 불일치 수
 * @param newMismatchCount 이번 대사에서 새로 열리거나 다시 열린 불일치 수
 */
public record SettlementReconcileQueryResult(LocalDate soldDate, long itemCount, long mismatchCount, long newMismatchCount) {

    public SettlementReconcileQueryResult {
        Objects.requireNonNull(soldDate, "soldDate");
        if (itemCount < 0 || mismatchCount < 0 || newMismatchCount < 0) {
            throw new IllegalArgumentException("counts must not be negative");
        }
    }
}
