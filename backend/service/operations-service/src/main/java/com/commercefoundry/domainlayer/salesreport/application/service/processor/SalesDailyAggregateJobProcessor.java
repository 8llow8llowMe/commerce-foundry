package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportRemoteFailure;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportSourcePort;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.OrderSalesSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.PaymentApprovalSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.ProductCategoryQueryResult;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 일별 매출 요약 집계 작업 {@value #TYPE} (#220, {@code sales-report.md}).
 *
 * <ul>
 *   <li>payload 가 비었으면(정기 실행 — {@code null} · 빈 문자열 · {@code {}}) 매장 시간대 오늘의 전날부터 거꾸로 {@code recompute-days} 일을,
 *       {@code {"date":"yyyy-MM-dd"}} 이면 그 하루만 집계한다. 최신 날짜부터 처리한다 — 시간 상한에 걸려도 가까운 날짜가 먼저 맞는다.</li>
 *   <li>하루마다 매장 시간대 [그날 00:00, 다음 날 00:00) 을 UTC 로 바꿔 order · payment 를 1일 창으로 부르고, 상품 아이디를 100개씩 product 에 물어
 *       카테고리를 붙인 뒤 그 날짜의 세 테이블을 한 트랜잭션에서 교체한다. 원천 호출은 트랜잭션 밖이고 날짜마다 트랜잭션이 따로다.</li>
 *   <li>원천 장애는 재시도 가능, 4xx · 응답 형식 이상 · 잘못된 payload · 기능 꺼짐은 재시도 불가로 끝낸다. 재시도는 처음 날짜부터 다시 한다(교체라 멱등).</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SalesDailyAggregateJobProcessor implements JobHandler {

    public static final String TYPE = "SALES_DAILY_AGGREGATE";
    static final String DISABLED = "SALES_REPORT_DISABLED";
    static final String PAYLOAD_INVALID = "SALES_REPORT_PAYLOAD_INVALID";
    /**
     * 한 시도의 시간 상한. 날짜 하나는 order 1번 + payment 1번 + product 최대 10번(상품 1000행 ÷ 100, 통화가 둘이고 둘 다 잘리면 20번)이다.
     * 원천의 서버 쪽 상한(order 읽기 트랜잭션 5초 · payment 2초 · product 짧은 조회 1초 안팎)으로 날짜당 최악 약 17초 → 기본 30일 약 8.5분,
     * 설정 상한 62일 약 17.6분. 보통은 날짜당 1 ~ 3초(30일 1 ~ 2분)다. 타임아웃이 나면 그 자리에서 재시도 가능 실패로 끝나므로 상한까지 늘어지지 않는다.
     */
    static final Duration MAX_RUN_DURATION = Duration.ofMinutes(20);

    private final SalesReportProperties properties;
    private final SalesReportSourcePort sources;
    private final SalesDailyReportWriteProcessor writer;
    private final ObjectMapper mapper;
    private final Clock clock;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.REPORT_READ;
    }

    @Override
    public String displayName() {
        return "일별 매출 요약 집계";
    }

    @Override
    public JobHandlerOptions options() {
        // 시도 횟수 · lease 는 엔진 기본값(3회 · 5분, heartbeat 가 연장)을 쓴다. 같은 날짜를 두 실행이 동시에 교체하지 않게 인스턴스당 하나만 돈다
        return new JobHandlerOptions(null, null, MAX_RUN_DURATION, 1);
    }

    @Override
    public String failureNotice(String errorCode) {
        if (errorCode == null) {
            return null;
        }
        return switch (errorCode) {
            case DISABLED -> "매출 리포트 집계가 꺼져 있습니다.";
            case PAYLOAD_INVALID -> "집계할 날짜를 확인해 주세요. 오늘 이후 날짜는 집계할 수 없습니다.";
            case "SALES_REPORT_SOURCE_UNAVAILABLE" -> "주문 · 결제 · 상품 정보를 잠시 불러오지 못했습니다. 잠시 후 자동으로 다시 시도합니다.";
            case "SALES_REPORT_SOURCE_REJECTED" -> "주문 · 결제 · 상품 정보를 불러오지 못했습니다. 시스템 설정 확인이 필요합니다.";
            case "SALES_REPORT_SOURCE_INVALID" -> "주문 · 결제 · 상품 정보의 형식이 맞지 않아 집계하지 못했습니다.";
            default -> null;
        };
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        if (!properties.enabled()) {
            throw new JobExecutionException(DISABLED, false);
        }
        ZoneId zone = properties.zone();
        List<LocalDate> dates = targetDates(execution.payloadJson(), LocalDate.now(clock.withZone(zone)));
        int truncatedDays = 0;
        for (int index = 0; index < dates.size(); index++) {
            LocalDate salesDate = dates.get(index);
            int percent = index * 100 / dates.size();
            String progress = (index + 1) + "/" + dates.size() + "일 매출 집계 중";
            execution.checkpoint(percent, progress);
            SalesDailyReport report = collect(salesDate, zone);
            if (execution.isCancelRequested()) {
                // 원천을 읽는 동안 취소 · lease 상실 · 시간 초과가 왔다 — 이 날짜를 쓰지 않는다. checkpoint 가 사유에 맞는 중단 신호를 던진다
                execution.checkpoint(percent, progress);
            }
            writer.replace(report);
            if (report.productsTruncated()) {
                truncatedDays++;
            }
        }
        log.info("sales daily aggregate finished. jobId={}, days={}, truncatedDays={}", execution.jobId(), dates.size(), truncatedDays);
        ObjectNode result = mapper.createObjectNode();
        result.put("processedDays", dates.size());
        result.put("truncatedDays", truncatedDays);
        result.put("fromDate", dates.get(dates.size() - 1).toString());
        result.put("toDate", dates.get(0).toString());
        return new JobOutcome(mapper.writeValueAsString(result));
    }

    /** 처리할 매장 시간대 날짜 — 최신 먼저. */
    List<LocalDate> targetDates(String payloadJson, LocalDate today) {
        JsonNode root = parsePayload(payloadJson);
        if (root.size() == 0) {
            List<LocalDate> recent = new ArrayList<>();
            for (int back = 1; back <= properties.recomputeDays(); back++) {
                recent.add(today.minusDays(back));
            }
            return recent;
        }
        JsonNode date = root.get("date");
        if (root.size() != 1 || date == null || !date.isString()) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        LocalDate requested;
        try {
            requested = LocalDate.parse(date.stringValue());
        } catch (DateTimeParseException exception) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        if (requested.isAfter(today)) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        return List.of(requested);
    }

    private JsonNode parsePayload(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return mapper.createObjectNode();
        }
        JsonNode root;
        try {
            root = mapper.readTree(payloadJson);
        } catch (JacksonException exception) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        if (root == null || !root.isObject()) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        return root;
    }

    /** 하루치 원천을 읽어 한 벌로 묶는다. 트랜잭션 밖이다. */
    private SalesDailyReport collect(LocalDate salesDate, ZoneId zone) {
        Instant from = salesDate.atStartOfDay(zone).toInstant();
        Instant to = salesDate.plusDays(1).atStartOfDay(zone).toInstant();
        OrderSalesSummaryQueryResult orders;
        PaymentApprovalSummaryQueryResult approvals;
        Map<Long, ProductCategoryQueryResult> categories;
        try {
            orders = sources.summarizeOrders(from, to);
            approvals = sources.summarizeApprovals(from, to);
            categories = categoriesOf(orders.products());
        } catch (SalesReportRemoteFailure failure) {
            throw new JobExecutionException(failure.getErrorCode(), failure.isRetryable(), "salesDate=" + salesDate);
        }
        try {
            return assemble(salesDate, orders, approvals, categories);
        } catch (IllegalArgumentException | NullPointerException exception) {
            // 어댑터 계약 검사를 지난 값이 도메인 불변식(중복 키 · 음수)에 걸렸다 — 다시 해도 같다
            throw new JobExecutionException(SalesReportRemoteFailure.Code.SALES_REPORT_SOURCE_INVALID.name(), false, "salesDate=" + salesDate);
        }
    }

    /** 상품 아이디를 {@link SalesReportSourcePort#MAX_PRODUCT_IDS}개씩 나눠 묻는다 — 상품마다 부르지 않는다. */
    private Map<Long, ProductCategoryQueryResult> categoriesOf(List<OrderSalesSummaryQueryResult.Product> products) {
        List<Long> productIds = new ArrayList<>(new LinkedHashSet<>(products.stream().map(OrderSalesSummaryQueryResult.Product::productId).toList()));
        Map<Long, ProductCategoryQueryResult> found = new HashMap<>();
        for (int start = 0; start < productIds.size(); start += SalesReportSourcePort.MAX_PRODUCT_IDS) {
            List<Long> chunk = productIds.subList(start, Math.min(start + SalesReportSourcePort.MAX_PRODUCT_IDS, productIds.size()));
            for (ProductCategoryQueryResult category : sources.findProductCategories(List.copyOf(chunk))) {
                found.put(category.productId(), category);
            }
        }
        return found;
    }

    private SalesDailyReport assemble(LocalDate salesDate, OrderSalesSummaryQueryResult orders, PaymentApprovalSummaryQueryResult approvals,
                                      Map<Long, ProductCategoryQueryResult> categories) {
        List<SalesDailyReport.Summary> summaries = orders.groups().stream()
            .map(group -> new SalesDailyReport.Summary(group.currency(), group.shippingScope(), group.paidOrderCount(), group.itemsAmount(),
                group.shippingFeeAmount(), group.grossAmount(), group.refundedAmount(), group.netAmount(), group.cancellationOrderCount(), group.returnOrderCount()))
            .toList();
        List<SalesDailyReport.Product> products = orders.products().stream()
            .map(item -> toProduct(item, categories.get(item.productId())))
            .toList();
        List<SalesDailyReport.PaymentMethod> paymentMethods = approvals.groups().stream()
            .map(group -> new SalesDailyReport.PaymentMethod(group.currency(), group.method(), group.approvalCount(), group.grossApprovedAmount()))
            .toList();
        return new SalesDailyReport(salesDate, orders.definitionVersion(), orders.productsTruncated(), clock.instant(), summaries, products, paymentMethods);
    }

    /** 카테고리 응답에 없는 상품은 미분류(카테고리 칸 모두 null)다. */
    private static SalesDailyReport.Product toProduct(OrderSalesSummaryQueryResult.Product item, ProductCategoryQueryResult category) {
        if (category == null) {
            return new SalesDailyReport.Product(item.productId(), item.currency(), item.productName(), item.quantity(), item.lineAmount(), item.orderCount(),
                null, null, null, null);
        }
        return new SalesDailyReport.Product(item.productId(), item.currency(), item.productName(), item.quantity(), item.lineAmount(), item.orderCount(),
            category.categoryId(), category.categoryName(), category.rootCategoryId(), category.rootCategoryName());
    }
}
