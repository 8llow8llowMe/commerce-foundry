package com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.presenter;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportDetailResponse;
import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportDetailResponse.CurrencyDetail;
import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportDetailResponse.Evidence;
import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportDetailResponse.RankedProduct;
import com.commercefoundry.domainlayer.contributionmargin.application.info.ContributionMarginReportDetailInfo;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportSnapshot.ProductRow;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Reason;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Status;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Totals;
import java.util.List;
import java.util.stream.IntStream;
import org.springframework.stereotype.Component;

@Component
public class ContributionMarginReportDetailPresenter {

    private static final List<String> NOTICES = List.of(
        "광고비·고정비·실제 택배비·판매자 부담 반품 배송비는 집계에서 제외됩니다.",
        "공헌이익은 회계 순이익과 다른 지표입니다.",
        "이 리포트는 발급한 뒤 바뀌지 않습니다. 승인·환불이 늦게 반영되거나, 수수료가 확정되거나 다시 잠정이 되거나, 빠진 원가를 등록하면 "
            + "같은 기간으로 새 리포트를 만들어 주세요.");

    public ContributionMarginReportDetailResponse toResponse(ContributionMarginReportDetailInfo info) {
        return new ContributionMarginReportDetailResponse(Long.toString(info.reportId()), info.version(), info.generatedAt(), info.from(),
            info.to(), info.currency() == null ? null : info.currency().name(), info.currencies().stream().map(row -> {
                String currency = row.currency().name();
                return new CurrencyDetail(currency, evidence(row.totals(), currency), ranking(row.salesRanking(), currency),
                    ranking(row.marginRanking(), currency));
            }).toList(), NOTICES);
    }

    private static List<RankedProduct> ranking(List<ProductRow> products, String currency) {
        return IntStream.range(0, products.size()).mapToObj(i -> {
            ProductRow row = products.get(i);
            return new RankedProduct(i + 1, Long.toString(row.productId()), evidence(row.totals(), currency));
        }).toList();
    }

    private static Evidence evidence(Totals totals, String currency) {
        Status status = totals.status();
        return new Evidence(MoneyItem.of(totals.merchandiseNetSales(), currency), MoneyItem.of(totals.goodsCost(), currency),
            MoneyItem.of(totals.packagingCost(), currency), MoneyItem.of(totals.pgFee(), currency), MoneyItem.of(totals.unallocatedFee(), currency),
            MoneyItem.of(totals.netShippingRevenue(), currency), MoneyItem.of(totals.returnDeductionRevenue(), currency),
            status == Status.INCOMPLETE ? null : MoneyItem.of(totals.contributionMargin(), currency), statusMetadata(status),
            totals.reasons().stream().sorted().map(ContributionMarginReportDetailPresenter::reasonMetadata).toList());
    }

    private static CodeNameDescriptionMetadata statusMetadata(Status status) {
        return switch (status) {
            case COMPLETE -> CodeNameDescriptionMetadata.of(status.name(), "확정", "필요한 비용이 모두 확인됐습니다.");
            case ESTIMATED -> CodeNameDescriptionMetadata.of(status.name(), "잠정", "잠정 수수료를 포함한 금액입니다.");
            case INCOMPLETE -> CodeNameDescriptionMetadata.of(status.name(), "미완성", "확인되지 않은 비용이 있어 공헌이익을 표시하지 않습니다.");
        };
    }

    private static CodeNameDescriptionMetadata reasonMetadata(Reason reason) {
        String name = switch (reason) {
            case SKU_MISSING -> "SKU 누락";
            case GOODS_COST_MISSING -> "상품 원가 누락";
            case PACKAGING_COST_MISSING -> "포장비 누락";
            case GOODS_CURRENCY_MISMATCH -> "상품 원가 통화 불일치";
            case PACKAGING_CURRENCY_MISMATCH -> "포장비 통화 불일치";
            case FEE_UNAVAILABLE -> "수수료 미확보";
            case FEE_CURRENCY_MISMATCH -> "수수료 통화 불일치";
            case FEE_NOT_ALLOCATED -> "수수료 미배분";
            case FEE_PROVISIONAL -> "잠정 수수료";
        };
        String description = switch (reason) {
            case FEE_NOT_ALLOCATED -> "배부할 상품 금액이 없어 주문·통화 합계에만 수수료가 포함됩니다.";
            case FEE_PROVISIONAL -> "조회 시점의 수수료이며 아직 확정되지 않았습니다.";
            default -> "해당 비용의 확정 근거를 확인할 수 없습니다.";
        };
        return CodeNameDescriptionMetadata.of(reason.name(), name, description);
    }
}
