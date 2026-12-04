package com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * 결제별 PG 수수료 조회 응답 (#362) — operations 공헌이익 리포트가 결제별 비용으로 읽는다. 결제키 · PG 주문번호 · 거래키 · 회원 정보 · 정산 금액(거래 금액 · 지급 금액) 원문은 싣지 않는다.
 */
@Schema(description = "결제별 PG 정산 수수료와 확정 여부")
public record SettlementPaymentFeeInternalResponse(

    @Schema(description = "정산 수집 · 대사 기능이 켜져 있는가. false 면 정산 표를 읽지 않아 items 가 빈 배열이다 — 수수료를 모르는 것이지 0 이 아니다", example = "true")
    boolean settlementEnabled,

    @Schema(description = "요청 순서(중복 제거)의 결제별 수수료. 없는 결제 아이디는 빠진다")
    List<Item> items
) {

    @Schema(description = "결제 하나의 PG 수수료")
    public record Item(

        @Schema(description = "결제 시도 아이디", example = "4611686018427387906")
        String paymentId,

        @Schema(description = "수수료 확정 여부 — CONFIRMED(조회 시점에 대사 완료 · 이후 취소 · 반품이 생기면 다시 잠정) · PROVISIONAL(바뀔 수 있음) · UNAVAILABLE(알 수 없음)",
            example = "{\"code\":\"CONFIRMED\",\"name\":\"확정\",\"description\":\"대사를 마친 PG 정산 수수료입니다.\"}")
        CodeNameDescriptionMetadata feeStatus,

        @Schema(description = "순수수료 — 그 결제의 수집된 PG 거래(승인 · 취소) 수수료 합, 최소 화폐 단위 정수와 통화. 취소 거래의 수수료 환급으로 음수일 수 있다. "
            + "UNAVAILABLE 이면 null", nullable = true)
        MoneyItem feeAmount
    ) {
    }
}
