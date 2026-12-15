package com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportDetailResponse;
import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportDetailResponse.Evidence;
import com.commercefoundry.domainlayer.contributionmargin.application.info.ContributionMarginReportDetailInfo;
import com.commercefoundry.domainlayer.contributionmargin.application.info.ContributionMarginReportDetailInfo.CurrencyInfo;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportSnapshot.ProductRow;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Reason;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Totals;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 완료 기준 "고정비·광고비 등을 제외한 공헌이익임이 표시되며 회계 순이익으로 오인시키지 않는다"를 상세 응답 단위로 고정한다.
 */
class ContributionMarginReportDetailPresenterTest {

    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-11-08T00:00:00Z");
    private static final List<String> EXCLUSION_NOTICES = List.of(
        "광고비·고정비·실제 택배비·판매자 부담 반품 배송비는 집계에서 제외됩니다.",
        "공헌이익은 회계 순이익과 다른 지표입니다.");

    private final ContributionMarginReportDetailPresenter presenter = new ContributionMarginReportDetailPresenter();

    @Test
    void alwaysStatesExcludedCostsAndThatTheMetricIsNotAccountingNetIncomeEvenWithoutRows() {
        var response = presenter.toResponse(new ContributionMarginReportDetailInfo(3620001L, 1, TO, FROM, TO, CurrencyCode.KRW, List.of()));

        assertThat(response.currencies()).isEmpty();
        assertThat(response.notices()).containsExactlyElementsOf(EXCLUSION_NOTICES);
    }

    @Test
    void keepsTheSameNoticesForCompleteEstimatedAndIncompleteEvidenceInEveryCurrency() {
        var complete = totals(Set.of());
        var estimated = totals(Set.of(Reason.FEE_PROVISIONAL));
        var incomplete = totals(Set.of(Reason.GOODS_COST_MISSING));
        var info = new ContributionMarginReportDetailInfo(3620002L, 1, TO, FROM, TO, null, List.of(
            new CurrencyInfo(CurrencyCode.KRW, incomplete,
                List.of(new ProductRow(11L, complete), new ProductRow(12L, estimated), new ProductRow(13L, incomplete)),
                List.of(new ProductRow(11L, complete))),
            new CurrencyInfo(CurrencyCode.USD, complete, List.of(new ProductRow(21L, complete)), List.of(new ProductRow(21L, complete)))));

        var response = presenter.toResponse(info);

        assertThat(response.notices()).containsExactlyElementsOf(EXCLUSION_NOTICES);
        assertThat(evidence(response).map(Evidence::status).map(CodeNameDescriptionMetadata::code))
            .contains("COMPLETE", "ESTIMATED", "INCOMPLETE");
        assertThat(evidence(response).filter(row -> row.status().code().equals("INCOMPLETE")))
            .allSatisfy(row -> assertThat(row.contributionMargin()).isNull());
        assertThat(evidence(response).flatMap(row -> Stream.concat(Stream.of(row.status()), row.reasons().stream())))
            .allSatisfy(label -> assertThat(label.name() + label.description()).doesNotContain("순이익", "영업이익", "당기"));
    }

    private static Stream<Evidence> evidence(ContributionMarginReportDetailResponse response) {
        return response.currencies().stream().flatMap(currency -> Stream.concat(Stream.of(currency.totals()),
            Stream.concat(currency.salesRanking().stream(), currency.marginRanking().stream()).map(ContributionMarginReportDetailResponse.RankedProduct::totals)));
    }

    private static Totals totals(Set<Reason> reasons) {
        return new Totals(1_000, 400, 50, 30, 0, 0, 0, reasons);
    }
}
