package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@Schema(description = "재주문 추천 한 줄 (상품 옵션별). 금액 · 원가 · 공급처는 싣지 않는다")
public record ReorderSuggestionAdminItem(

    @Schema(description = "SKU 아이디", example = "4611686018427387904")
    String skuId,

    @Schema(description = "상품 아이디", example = "4611686018427387904")
    String productId,

    @Schema(description = "상품명")
    String productName,

    @Schema(description = "옵션 조합 키. 옵션 없는 상품은 빈 문자열")
    String optionValueKey,

    @Schema(description = "계산 시점 판매 가능 수량")
    long availableQuantity,

    @Schema(description = "판매 기간 동안 팔린 수량 (결제 후 취소 · 반품으로 돌아온 수량 제외)")
    long netSoldQuantity,

    @Schema(description = "판매 속도 계산에 쓴 일수 (판매 기간과 등록 후 일수 중 짧은 쪽)")
    int effectiveDays,

    @Schema(description = "지금 재고로 버틸 수 있는 일수. 판매가 없으면 null", nullable = true)
    Long daysOfCover,

    @Schema(description = "계산에 쓴 납기(일). 납기를 모르면 null", nullable = true)
    Integer leadTimeDays,

    @Schema(description = "납기 출처 — SKU(상품별 납기) / DEFAULT(기본 납기) / NONE(납기 없음)")
    CodeNameDescriptionMetadata leadTimeSource,

    @Schema(description = "계산 시점 입고 예정 수량. 모르면 null", nullable = true)
    Long incomingQuantity,

    @Schema(description = "재고가 이 수량 이하로 내려가면 주문할 때. 납기를 모르면 null", nullable = true)
    Long reorderPointQuantity,

    @Schema(description = "추천 주문 수량 (0 이상). 납기를 모르면 null — 자동으로 주문하지 않는다", nullable = true)
    Long recommendedQuantity,

    @Schema(description = "최근 7일 판매 수량")
    long recentSoldQuantity,

    @Schema(description = "그 전 7일(8~14일 전) 판매 수량")
    long previousSoldQuantity,

    @Schema(description = "추천 상태 — REORDER_NOW(지금 주문 필요) / LEAD_TIME_MISSING(납기 입력 필요) / SUFFICIENT(재고 충분) / NO_RECENT_SALES(최근 판매 없음)")
    CodeNameDescriptionMetadata status,

    @Schema(description = "계산을 믿기 전에 확인할 점. 없으면 빈 배열")
    List<CodeNameDescriptionMetadata> uncertainties,

    @Schema(description = "조회 시점의 옵션 표시명. 옵션이 없으면 null", example = "색상: 빨강 · 사이즈: M", nullable = true)
    String optionName,

    @Schema(description = "요청자 본인의 현재 추천 세대에 대한 저장 설명. 볼 수 있는 설명이 없으면 null", nullable = true)
    String explanation,

    @Schema(description = "저장 설명 생성 시각(UTC). 볼 수 있는 설명이 없으면 null", nullable = true)
    Instant explanationGeneratedAt
) {
}
