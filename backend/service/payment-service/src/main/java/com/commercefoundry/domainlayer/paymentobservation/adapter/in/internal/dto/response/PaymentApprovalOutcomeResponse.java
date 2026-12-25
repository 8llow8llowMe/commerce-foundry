package com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@Schema(description = "기간 안 결제 승인 결과의 통화별 주문 수 (급증 판정 아님). 결제키 · 주문/회원/결제 아이디 · 금액 · 실패 코드 · PG 메시지 없음")
public record PaymentApprovalOutcomeResponse(

    @Schema(description = "통화별 건수. 통화 코드 오름차순, 기간 안에 실패나 승인이 하나라도 있는 통화만")
    List<CurrencyOutcome> currencies
) {

    public record CurrencyOutcome(

        @Schema(description = "결제 통화 코드", example = "KRW")
        String currency,

        @Schema(description = "승인이 실패한 시도가 있는 서로 다른 주문 수. 뒤에 다시 결제해 성공한 주문도 센다", example = "3")
        long failedOrderCount,

        @Schema(description = "정상 승인된 시도가 있는 서로 다른 주문 수. 승인 뒤 취소한 결제를 포함하고 늦은 승인은 뺀다", example = "12")
        long approvedOrderCount,

        @Schema(description = "실패한 시도의 승인 요청 시작 시각 중 가장 늦은 값 (UTC, 마이크로초). 실패가 없으면 null", nullable = true)
        Instant lastFailedAttemptAt
    ) {
    }
}
