package com.commercefoundry.domainlayer.settlement.application.model;

import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import java.util.Objects;

/**
 * 수집 결과 저장의 결과.
 *
 * @param day 저장한 매출일 요약 (COLLECTED)
 * @param staleDeletedCount 이번 PG 응답에 없어 지운, 같은 매출일로 저장돼 있던 거래 수
 */
public record SettlementCollectionOutcome(SettlementDay day, int staleDeletedCount) {

    public SettlementCollectionOutcome {
        Objects.requireNonNull(day, "day");
        if (staleDeletedCount < 0) {
            throw new IllegalArgumentException("지운 거래 수는 음수일 수 없습니다");
        }
    }
}
