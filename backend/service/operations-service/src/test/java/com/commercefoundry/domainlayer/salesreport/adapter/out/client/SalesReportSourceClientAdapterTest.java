package com.commercefoundry.domainlayer.salesreport.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.OrderSalesSummaryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.PaymentApprovalSummaryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.ProductCategoryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse.Group;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse.Money;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.PaymentApprovalSummaryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.ProductCategoryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.support.SalesReportSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportRemoteFailure;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportRemoteFailure.Code;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.OrderSalesSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.PaymentApprovalSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.ProductCategoryQueryResult;
import feign.FeignException;
import feign.Request;
import feign.RetryableException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 매출 원천 호출 어댑터 · support — 정상 매핑, 성공 봉투 아님 · 빈 본문 · 계약 위반은 재시도 불가 INVALID, 4xx 는 재시도 불가 REJECTED,
 * 5xx · 전송 실패 · 서킷 열림은 재시도 UNAVAILABLE 이고 원격 본문 · 원인을 싣지 않는다.
 */
class SalesReportSourceClientAdapterTest {

    private static final Instant FROM = Instant.parse("2026-11-27T15:00:00Z");
    private static final Instant TO = Instant.parse("2026-11-28T15:00:00Z");

    private final OrderSalesSummaryClient orderClient = mock(OrderSalesSummaryClient.class);
    private final PaymentApprovalSummaryClient paymentClient = mock(PaymentApprovalSummaryClient.class);
    private final ProductCategoryClient productClient = mock(ProductCategoryClient.class);
    private final CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
    private final SalesReportSourceClientAdapter adapter =
        new SalesReportSourceClientAdapter(orderClient, paymentClient, productClient, new SalesReportSourceInternalResponseSupport(registry));

    private static Money krw(long amount) {
        return new Money(amount, "KRW");
    }

    private static Group domesticGroup() {
        return new Group("DOMESTIC", 3L, krw(90000), krw(3000), krw(93000), krw(10000), krw(83000), 1L, 0L);
    }

    private static OrderSalesSummaryInternalResponse.Product product(String productId, String currency) {
        return new OrderSalesSummaryInternalResponse.Product(productId, "저고리", 2L, new Money(60000L, currency), 2L);
    }

    private static OrderSalesSummaryInternalResponse orderBody(List<Group> groups, List<OrderSalesSummaryInternalResponse.Product> products) {
        return new OrderSalesSummaryInternalResponse(FROM, TO, "v1", groups, products, Boolean.FALSE);
    }

    private void orderReturns(OrderSalesSummaryInternalResponse body) {
        when(orderClient.summarize(FROM.toString(), TO.toString())).thenReturn(Response.success(body));
    }

    private static void assertFailure(Runnable call, Code code, boolean retryable) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(SalesReportRemoteFailure.class, failure -> {
            assertThat(failure.getCode()).isEqualTo(code);
            assertThat(failure.isRetryable()).isEqualTo(retryable);
            assertThat(failure).hasNoCause();
            assertThat(failure.getMessage()).isNull();
        });
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://order-service/internal/v1/orders/sales-summary", Map.of(), null, StandardCharsets.UTF_8, null);
    }

    @Test
    void mapsOrderSummaryWithInstantQueryAndCurrencyFromAmounts() {
        orderReturns(orderBody(List.of(domesticGroup()), List.of(product("7301", "KRW"), product("7301", "USD"))));

        OrderSalesSummaryQueryResult result = adapter.summarizeOrders(FROM, TO);

        assertThat(result.definitionVersion()).isEqualTo("v1");
        assertThat(result.productsTruncated()).isFalse();
        assertThat(result.groups()).containsExactly(new OrderSalesSummaryQueryResult.Group("KRW", "DOMESTIC", 3, 90000, 3000, 93000, 10000, 83000, 1, 0));
        assertThat(result.products()).containsExactly(
            new OrderSalesSummaryQueryResult.Product(7301, "KRW", "저고리", 2, 60000, 2),
            new OrderSalesSummaryQueryResult.Product(7301, "USD", "저고리", 2, 60000, 2));
    }

    @Test
    void rejectsNonSuccessEnvelopeAndEmptyBody() {
        when(orderClient.summarize(FROM.toString(), TO.toString())).thenReturn(Response.fail("ORDER_059", "person@example.invalid"));
        assertFailure(() -> adapter.summarizeOrders(FROM, TO), Code.SALES_REPORT_SOURCE_INVALID, false);

        when(orderClient.summarize(FROM.toString(), TO.toString())).thenReturn(Response.success(null));
        assertFailure(() -> adapter.summarizeOrders(FROM, TO), Code.SALES_REPORT_SOURCE_INVALID, false);

        when(paymentClient.summarize(FROM.toString(), TO.toString())).thenReturn(null);
        assertFailure(() -> adapter.summarizeApprovals(FROM, TO), Code.SALES_REPORT_SOURCE_INVALID, false);

        when(productClient.getCategories(List.of(7301L))).thenReturn(Response.fail("PRODUCT_199", "private"));
        assertFailure(() -> adapter.findProductCategories(List.of(7301L)), Code.SALES_REPORT_SOURCE_INVALID, false);
    }

    @Test
    void rejectsOrderSummaryWithAnotherWindowStart() {
        orderReturns(new OrderSalesSummaryInternalResponse(FROM.plusSeconds(1), TO, "v1", List.of(domesticGroup()), List.of(), false));

        assertFailure(() -> adapter.summarizeOrders(FROM, TO), Code.SALES_REPORT_SOURCE_INVALID, false);
    }

    @Test
    void rejectsApprovalSummaryWithAnotherWindowEnd() {
        when(paymentClient.summarize(FROM.toString(), TO.toString()))
            .thenReturn(Response.success(new PaymentApprovalSummaryInternalResponse(FROM, TO.plusSeconds(1), List.of())));

        assertFailure(() -> adapter.summarizeApprovals(FROM, TO), Code.SALES_REPORT_SOURCE_INVALID, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NEGATIVE_AMOUNT", "CURRENCY_MISMATCH", "MISSING_COUNT", "DUPLICATE_GROUP", "DUPLICATE_PRODUCT", "BAD_PRODUCT_ID",
        "MISSING_TRUNCATED", "MISSING_VERSION", "LONG_NAME", "BAD_SCOPE"})
    void rejectsOrderBodyOutsideContract(String violation) {
        Group group = domesticGroup();
        List<Group> groups = List.of(group);
        List<OrderSalesSummaryInternalResponse.Product> products = List.of(product("7301", "KRW"));
        OrderSalesSummaryInternalResponse body = switch (violation) {
            case "NEGATIVE_AMOUNT" -> orderBody(List.of(new Group("DOMESTIC", 3L, krw(-1), krw(0), krw(0), krw(0), krw(0), 0L, 0L)), products);
            case "CURRENCY_MISMATCH" -> orderBody(List.of(new Group("DOMESTIC", 3L, krw(1), new Money(0L, "USD"), krw(1), krw(0), krw(1), 0L, 0L)), products);
            case "MISSING_COUNT" -> orderBody(List.of(new Group("DOMESTIC", null, krw(1), krw(0), krw(1), krw(0), krw(1), 0L, 0L)), products);
            case "DUPLICATE_GROUP" -> orderBody(List.of(group, group), products);
            case "DUPLICATE_PRODUCT" -> orderBody(groups, List.of(product("7301", "KRW"), product("7301", "KRW")));
            case "BAD_PRODUCT_ID" -> orderBody(groups, List.of(product("0", "KRW")));
            case "MISSING_TRUNCATED" -> new OrderSalesSummaryInternalResponse(FROM, TO, "v1", groups, products, null);
            case "MISSING_VERSION" -> new OrderSalesSummaryInternalResponse(FROM, TO, " ", groups, products, Boolean.FALSE);
            case "LONG_NAME" -> orderBody(groups, List.of(new OrderSalesSummaryInternalResponse.Product("7301", "가".repeat(201), 1L, krw(1), 1L)));
            default -> orderBody(List.of(new Group("domestic", 3L, krw(1), krw(0), krw(1), krw(0), krw(1), 0L, 0L)), products);
        };
        orderReturns(body);

        assertFailure(() -> adapter.summarizeOrders(FROM, TO), Code.SALES_REPORT_SOURCE_INVALID, false);
    }

    @Test
    void mapsApprovalSummaryKeepingOnlyMethodCode() {
        var group = new PaymentApprovalSummaryInternalResponse.Group(new PaymentApprovalSummaryInternalResponse.Method("CARD", "카드", "카드 결제"), 4L,
            new PaymentApprovalSummaryInternalResponse.Money(120000L, "KRW"));
        when(paymentClient.summarize(FROM.toString(), TO.toString()))
            .thenReturn(Response.success(new PaymentApprovalSummaryInternalResponse(FROM, TO, List.of(group))));

        PaymentApprovalSummaryQueryResult result = adapter.summarizeApprovals(FROM, TO);

        assertThat(result.groups()).containsExactly(new PaymentApprovalSummaryQueryResult.Group("KRW", "CARD", 4, 120000));
    }

    @Test
    void rejectsDuplicateApprovalGroup() {
        var group = new PaymentApprovalSummaryInternalResponse.Group(new PaymentApprovalSummaryInternalResponse.Method("CARD", "카드", "카드 결제"), 4L,
            new PaymentApprovalSummaryInternalResponse.Money(120000L, "KRW"));
        when(paymentClient.summarize(FROM.toString(), TO.toString()))
            .thenReturn(Response.success(new PaymentApprovalSummaryInternalResponse(FROM, TO, List.of(group, group))));

        assertFailure(() -> adapter.summarizeApprovals(FROM, TO), Code.SALES_REPORT_SOURCE_INVALID, false);
    }

    @Test
    void mapsProductCategoriesAndRejectsBadIds() {
        var item = new ProductCategoryInternalResponse.Item("7301", "1011", "저고리", "1001", "상의");
        when(productClient.getCategories(List.of(7301L, 7302L))).thenReturn(Response.success(new ProductCategoryInternalResponse(List.of(item))));

        assertThat(adapter.findProductCategories(List.of(7301L, 7302L)))
            .containsExactly(new ProductCategoryQueryResult(7301, 1011, "저고리", 1001, "상의"));

        var broken = new ProductCategoryInternalResponse.Item("7301", "99999999999999999999", "저고리", "1001", "상의");
        when(productClient.getCategories(List.of(7301L))).thenReturn(Response.success(new ProductCategoryInternalResponse(List.of(broken))));
        assertFailure(() -> adapter.findProductCategories(List.of(7301L)), Code.SALES_REPORT_SOURCE_INVALID, false);
    }

    @Test
    void refusesEmptyOrOversizedIdChunkWithoutCalling() {
        assertThatThrownBy(() -> adapter.findProductCategories(List.of())).isInstanceOf(IllegalArgumentException.class);
        List<Long> tooMany = java.util.stream.LongStream.rangeClosed(1, 101).boxed().toList();
        assertThatThrownBy(() -> adapter.findProductCategories(tooMany)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(productClient);
    }

    @Test
    void mapsHttpErrorsWithoutRemoteBody() {
        for (int status : new int[] {400, 403, 404, 500, 503}) {
            feign.Response response = feign.Response.builder().status(status).reason("private").request(request())
                .body("person@example.invalid", StandardCharsets.UTF_8).build();
            doThrow(FeignException.errorStatus("summarize", response)).when(orderClient).summarize(FROM.toString(), TO.toString());

            boolean serverError = status >= 500;
            assertFailure(() -> adapter.summarizeOrders(FROM, TO),
                serverError ? Code.SALES_REPORT_SOURCE_UNAVAILABLE : Code.SALES_REPORT_SOURCE_REJECTED, serverError);
        }
    }

    @Test
    void transportFailureAndOpenCircuitAreRetryable() {
        doThrow(new RetryableException(-1, "person@example.invalid", Request.HttpMethod.GET, new IOException("secret"), (Long) null, request()))
            .when(paymentClient).summarize(FROM.toString(), TO.toString());
        assertFailure(() -> adapter.summarizeApprovals(FROM, TO), Code.SALES_REPORT_SOURCE_UNAVAILABLE, true);

        registry.circuitBreaker(SalesReportSourceInternalResponseSupport.PRODUCT_CIRCUIT).transitionToOpenState();
        assertFailure(() -> adapter.findProductCategories(List.of(7301L)), Code.SALES_REPORT_SOURCE_UNAVAILABLE, true);
    }

    @Test
    void undecodableBodyIsNotRetryable() {
        doThrow(new DecodeException(200, "person@example.invalid", request())).when(orderClient).summarize(FROM.toString(), TO.toString());

        assertFailure(() -> adapter.summarizeOrders(FROM, TO), Code.SALES_REPORT_SOURCE_INVALID, false);
    }
}
