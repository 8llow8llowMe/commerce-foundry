package com.commercefoundry.domainlayer.salesreport.application.port.out;

import com.commercefoundry.domainlayer.salesreport.application.port.out.query.OrderSalesSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.PaymentApprovalSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.ProductCategoryQueryResult;
import java.time.Instant;
import java.util.List;

/**
 * 일별 매출 요약의 원천 — order · payment · product internal 집계. 실패는 {@code SalesReportRemoteFailure} 로만 알린다.
 * 트랜잭션 밖(작업 워커 스레드)에서 부른다.
 */
public interface SalesReportSourcePort {

    /** 결제 승인 시각 {@code [from, to)}(UTC) 코호트의 주문 매출. 구간은 31일 이하다. */
    OrderSalesSummaryQueryResult summarizeOrders(Instant from, Instant to);

    /** PG 승인 시각 {@code [from, to)}(UTC)의 통화 · 결제수단별 정상 승인. 구간은 31일 이하다. */
    PaymentApprovalSummaryQueryResult summarizeApprovals(Instant from, Instant to);

    /** 상품의 대표 · 최상위 카테고리. {@code productIds} 는 1 ~ {@value #MAX_PRODUCT_IDS}개, 중복 없음. 응답에 없는 상품은 결과에서 빠진다. */
    List<ProductCategoryQueryResult> findProductCategories(List<Long> productIds);

    /** product 카테고리 벌크 조회 한 번의 아이디 상한 (product {@code ProductCategoryInternalController}). */
    int MAX_PRODUCT_IDS = 100;
}
