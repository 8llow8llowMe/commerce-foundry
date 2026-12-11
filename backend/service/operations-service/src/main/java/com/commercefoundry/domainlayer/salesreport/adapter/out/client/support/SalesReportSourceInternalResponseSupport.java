package com.commercefoundry.domainlayer.salesreport.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.PaymentApprovalSummaryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.ProductCategoryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportRemoteFailure;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.OrderSalesSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.PaymentApprovalSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.ProductCategoryQueryResult;
import com.commercefoundry.global.support.RemoteResultCodes;
import feign.FeignException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 매출 원천(order · payment · product internal) 호출의 서킷 · 예외 변환 · 응답 계약 검사 ({@code coding-conventions.md} §10).
 * Feign 예외 · 원격 응답 모양을 이 밖으로 내보내지 않는다. 로그에는 대상 · status · 예외 타입 · 코드 모양의 resultCode 만 남긴다.
 *
 * <ul>
 *   <li>서킷은 대상 서비스 공용 인스턴스 {@value #ORDER_CIRCUIT} · {@value #PAYMENT_CIRCUIT} · {@value #PRODUCT_CIRCUIT} 다(4xx 는 {@code ignore-exceptions}).</li>
 *   <li>4xx — 서비스 토큰 · 허용 호출자 · 요청 창 문제라 다시 해도 같다: {@code SALES_REPORT_SOURCE_REJECTED}(재시도 불가).</li>
 *   <li>본문 해석 실패 · 성공 봉투가 아님 · 계약 위반(빠진 칸 · 음수 · 중복 키 · 행 안 통화 불일치 · 길이 초과) — {@code SALES_REPORT_SOURCE_INVALID}(재시도 불가).
 *       계약 검사는 서킷 밖에서 한다 — 대상은 응답했으므로 장애로 세지 않는다.</li>
 *   <li>서킷 열림 · 전송 실패 · 타임아웃 · 5xx — {@code SALES_REPORT_SOURCE_UNAVAILABLE}(재시도).</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SalesReportSourceInternalResponseSupport {

    public static final String ORDER_CIRCUIT = "order-service";
    public static final String PAYMENT_CIRCUIT = "payment-service";
    public static final String PRODUCT_CIRCUIT = "product-service";

    /** 저장 칸 길이와 같다 (sales_daily_* 엔티티). 넘으면 잘라 넣지 않고 거절한다. */
    static final int MAX_DEFINITION_VERSION = 20;
    static final int MAX_PRODUCT_NAME = 200;
    static final int MAX_CATEGORY_NAME = 100;

    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,29}");
    private static final Pattern POSITIVE_ID = Pattern.compile("[1-9][0-9]{0,18}");

    private final CircuitBreakerRegistry registry;

    public <T> T call(String circuit, Supplier<T> remoteCall) {
        try {
            return registry.circuitBreaker(circuit).executeSupplier(remoteCall);
        } catch (FeignException.FeignClientException exception) {
            log.error("sales report source rejected request. circuitBreaker={}, status={}", circuit, exception.status());
            throw SalesReportRemoteFailure.rejected();
        } catch (DecodeException exception) {
            log.error("sales report source response could not be decoded. circuitBreaker={}", circuit);
            throw SalesReportRemoteFailure.invalid();
        } catch (FeignException | CallNotPermittedException exception) {
            log.warn("sales report source unavailable. circuitBreaker={}, type={}", circuit, exception.getClass().getSimpleName());
            throw SalesReportRemoteFailure.unavailable();
        }
    }

    public OrderSalesSummaryQueryResult toOrderSummary(Response<OrderSalesSummaryInternalResponse> response, Instant from, Instant to) {
        OrderSalesSummaryInternalResponse body = successBody(response, ORDER_CIRCUIT);
        requireWindow(ORDER_CIRCUIT, from, to, body.from(), body.to());
        String definitionVersion = body.definitionVersion();
        if (definitionVersion == null || definitionVersion.isBlank() || definitionVersion.length() > MAX_DEFINITION_VERSION
            || body.groups() == null || body.products() == null || body.productsTruncated() == null) {
            throw invalid(ORDER_CIRCUIT, "body");
        }
        List<OrderSalesSummaryQueryResult.Group> groups = new ArrayList<>();
        Set<String> groupKeys = new HashSet<>();
        for (OrderSalesSummaryInternalResponse.Group group : body.groups()) {
            if (group == null || !matches(CODE, group.shippingScope()) || group.itemsAmount() == null) {
                throw invalid(ORDER_CIRCUIT, "group");
            }
            String currency = group.itemsAmount().currency();
            if (!matches(CURRENCY, currency) || !groupKeys.add(currency + "|" + group.shippingScope())) {
                throw invalid(ORDER_CIRCUIT, "group key");
            }
            groups.add(new OrderSalesSummaryQueryResult.Group(currency, group.shippingScope(), count(group.paidOrderCount(), ORDER_CIRCUIT),
                amount(group.itemsAmount(), currency), amount(group.shippingFeeAmount(), currency), amount(group.grossAmount(), currency),
                amount(group.refundedAmount(), currency), amount(group.netAmount(), currency),
                count(group.cancellationOrderCount(), ORDER_CIRCUIT), count(group.returnOrderCount(), ORDER_CIRCUIT)));
        }
        List<OrderSalesSummaryQueryResult.Product> products = new ArrayList<>();
        Set<String> productKeys = new HashSet<>();
        for (OrderSalesSummaryInternalResponse.Product product : body.products()) {
            if (product == null || product.lineAmount() == null || product.productName() == null || product.productName().length() > MAX_PRODUCT_NAME) {
                throw invalid(ORDER_CIRCUIT, "product");
            }
            long productId = positiveId(product.productId(), ORDER_CIRCUIT);
            String currency = product.lineAmount().currency();
            if (!matches(CURRENCY, currency) || !productKeys.add(productId + "|" + currency)) {
                throw invalid(ORDER_CIRCUIT, "product key");
            }
            products.add(new OrderSalesSummaryQueryResult.Product(productId, currency, product.productName(), count(product.quantity(), ORDER_CIRCUIT),
                amount(product.lineAmount(), currency), count(product.orderCount(), ORDER_CIRCUIT)));
        }
        return new OrderSalesSummaryQueryResult(definitionVersion, groups, products, body.productsTruncated());
    }

    public PaymentApprovalSummaryQueryResult toApprovalSummary(Response<PaymentApprovalSummaryInternalResponse> response, Instant from, Instant to) {
        PaymentApprovalSummaryInternalResponse body = successBody(response, PAYMENT_CIRCUIT);
        requireWindow(PAYMENT_CIRCUIT, from, to, body.from(), body.to());
        if (body.groups() == null) {
            throw invalid(PAYMENT_CIRCUIT, "body");
        }
        List<PaymentApprovalSummaryQueryResult.Group> groups = new ArrayList<>();
        Set<String> groupKeys = new HashSet<>();
        for (PaymentApprovalSummaryInternalResponse.Group group : body.groups()) {
            if (group == null || group.method() == null || !matches(CODE, group.method().code()) || group.grossApprovedAmount() == null) {
                throw invalid(PAYMENT_CIRCUIT, "group");
            }
            String currency = group.grossApprovedAmount().currency();
            Long approvedAmount = group.grossApprovedAmount().amount();
            if (!matches(CURRENCY, currency) || approvedAmount == null || approvedAmount < 0 || !groupKeys.add(currency + "|" + group.method().code())) {
                throw invalid(PAYMENT_CIRCUIT, "group key");
            }
            groups.add(new PaymentApprovalSummaryQueryResult.Group(currency, group.method().code(), count(group.approvalCount(), PAYMENT_CIRCUIT), approvedAmount));
        }
        return new PaymentApprovalSummaryQueryResult(groups);
    }

    public List<ProductCategoryQueryResult> toProductCategories(Response<ProductCategoryInternalResponse> response) {
        ProductCategoryInternalResponse body = successBody(response, PRODUCT_CIRCUIT);
        if (body.products() == null) {
            throw invalid(PRODUCT_CIRCUIT, "body");
        }
        List<ProductCategoryQueryResult> categories = new ArrayList<>();
        Set<Long> productIds = new HashSet<>();
        for (ProductCategoryInternalResponse.Item item : body.products()) {
            if (item == null || !validName(item.categoryName()) || !validName(item.rootCategoryName())) {
                throw invalid(PRODUCT_CIRCUIT, "item");
            }
            long productId = positiveId(item.productId(), PRODUCT_CIRCUIT);
            if (!productIds.add(productId)) {
                throw invalid(PRODUCT_CIRCUIT, "item key");
            }
            categories.add(new ProductCategoryQueryResult(productId, positiveId(item.categoryId(), PRODUCT_CIRCUIT), item.categoryName(),
                positiveId(item.rootCategoryId(), PRODUCT_CIRCUIT), item.rootCategoryName()));
        }
        return categories;
    }

    private <T> T successBody(Response<T> response, String source) {
        if (response == null || response.dataHeader() == null || !response.dataHeader().success() || response.dataBody() == null) {
            log.error("sales report source response violates contract. circuitBreaker={}, resultCode={}", source,
                response == null || response.dataHeader() == null ? null : RemoteResultCodes.loggable(response.dataHeader().resultCode()));
            throw SalesReportRemoteFailure.invalid();
        }
        return response.dataBody();
    }

    private static void requireWindow(String source, Instant requestedFrom, Instant requestedTo, Instant responseFrom, Instant responseTo) {
        if (!requestedFrom.equals(responseFrom) || !requestedTo.equals(responseTo)) {
            throw invalid(source, "window");
        }
    }

    private static long amount(OrderSalesSummaryInternalResponse.Money money, String currency) {
        if (money == null || money.amount() == null || money.amount() < 0 || !currency.equals(money.currency())) {
            throw invalid(ORDER_CIRCUIT, "amount");
        }
        return money.amount();
    }

    private static long count(Long value, String source) {
        if (value == null || value < 0) {
            throw invalid(source, "count");
        }
        return value;
    }

    private static long positiveId(String value, String source) {
        if (!matches(POSITIVE_ID, value)) {
            throw invalid(source, "id");
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            // 19자리 중 long 범위를 넘는 값
            throw invalid(source, "id");
        }
    }

    private static boolean validName(String name) {
        return name != null && !name.isBlank() && name.length() <= MAX_CATEGORY_NAME;
    }

    private static boolean matches(Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches();
    }

    /** 원격 본문 · 값은 남기지 않는다 — 어느 원천의 어느 부분인지만. */
    private static SalesReportRemoteFailure invalid(String source, String part) {
        log.error("sales report source response violates contract. circuitBreaker={}, part={}", source, part);
        return SalesReportRemoteFailure.invalid();
    }
}
