package com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@Schema(description = "저장된 공헌이익 리포트 상세")
public record ContributionMarginReportDetailResponse(
    @Schema(description = "리포트 식별자. 생성 요청이 반환한 작업 식별자와 같습니다.", type = "string", example = "9250000000000001")
    String reportId,

    @Schema(description = "계산·조회 계약 버전", example = "1")
    int definitionVersion,

    @Schema(description = "성공 결과가 확정된 UTC 시각")
    Instant generatedAt,

    @Schema(description = "결제 승인 구간의 시작 시각(포함)")
    Instant from,

    @Schema(description = "결제 승인 구간의 종료 시각(미포함)")
    Instant to,

    @Schema(description = "요청 판매 통화. 미지정이면 전체 통화", nullable = true, allowableValues = {"KRW", "USD"})
    String currency,

    @Schema(description = "통화별 요약과 상품 순위")
    List<CurrencyDetail> currencies,

    @Schema(description = "항상 제공하는 안내. 산식에서 제외된 비용, 회계 순이익과의 차이, 발급한 뒤 바뀌지 않아 새 리포트가 필요한 경우의 순서입니다.")
    List<String> notices
) {

    @Schema(description = "통화별 합계와 상위 상품")
    public record CurrencyDetail(
        @Schema(description = "판매 통화", allowableValues = {"KRW", "USD"})
        String currency,

        @Schema(description = "통화 전체의 비용 근거")
        Evidence totals,

        @Schema(description = "상품 순매출 상위 20개")
        List<RankedProduct> salesRanking,

        @Schema(description = "확정된 공헌이익 상위 20개")
        List<RankedProduct> marginRanking
    ) {
    }

    @Schema(description = "순위 및 상품 비용 근거")
    public record RankedProduct(
        @Schema(description = "동률 시 상품 식별자 오름차순을 적용한 순번", example = "1")
        int rank,

        @Schema(description = "상품 식별자", type = "string", example = "9250000000000002")
        String productId,

        @Schema(description = "해당 상품의 비용 근거")
        Evidence totals
    ) {
    }

    @Schema(description = "확정·잠정·미완성 상태와 확인된 금액 구성")
    public record Evidence(
        @Schema(description = "상품 순매출")
        MoneyItem merchandiseNetSales,

        @Schema(description = "조회에서 확인된 상품 원가 합계")
        MoneyItem knownGoodsCost,

        @Schema(description = "조회에서 확인된 포장비 합계")
        MoneyItem knownPackagingCost,

        @Schema(description = "조회에서 확인된 부호 있는 순수수료. 잠정분과 미배분 수수료를 포함할 수 있습니다.")
        MoneyItem knownNetPaymentFee,

        @Schema(description = "순수수료에 포함된 미배분 몫")
        MoneyItem unallocatedPaymentFee,

        @Schema(description = "공헌이익 산식에 포함하지 않는 순배송비 수입")
        MoneyItem netShippingRevenue,

        @Schema(description = "공헌이익 산식에 포함하지 않는 반품 차감 수입")
        MoneyItem returnDeductionRevenue,

        @Schema(description = "상태가 미완성이면 null, 잠정이면 잠정 공헌이익", nullable = true)
        MoneyItem contributionMargin,

        @Schema(description = "확정(COMPLETE)·잠정(ESTIMATED)·미완성(INCOMPLETE) 상태")
        CodeNameDescriptionMetadata status,

        @Schema(description = "비용 근거가 잠정이거나 미완성인 이유")
        List<CodeNameDescriptionMetadata> reasons
    ) {
    }
}
