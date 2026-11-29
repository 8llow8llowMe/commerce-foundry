package com.commercefoundry.domainlayer.settlement.application.port.out.query;

import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;

/** 어드민 매출일 요약에 필요한 칸만 읽는다. 실행 아이디 · 실행 시작 시각 · 버전 같은 내부 실행 정보는 없다. */
public record SettlementDayAdminQueryResult(
    LocalDate soldDate, SettlementDayStatus status, int itemCount, long pgAmountTotal, long feeTotal, long payOutTotal, CurrencyCode currency,
    int mismatchCount, Instant collectedAt, Instant reconciledAt
) {
}
