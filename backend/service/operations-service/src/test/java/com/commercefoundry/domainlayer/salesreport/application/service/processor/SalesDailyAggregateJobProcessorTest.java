package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static com.commercefoundry.domainlayer.job.support.JobFixtures.handler;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.handlers;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportRemoteFailure;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportSourcePort;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.OrderSalesSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.PaymentApprovalSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.ProductCategoryQueryResult;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * 일별 매출 요약 핸들러 — 포트 · 쓰기 Processor 는 mock 이다.
 * 시계는 2026-11-29T16:30Z = Asia/Seoul 2026-11-30 01:30 이라 "어제" 는 11-29 다(UTC 날짜로 계산하면 하루 어긋난다).
 */
class SalesDailyAggregateJobProcessorTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T16:30:00Z"), ZoneOffset.UTC);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final SalesReportSourcePort sources = mock(SalesReportSourcePort.class);
    private final SalesDailyReportWriteProcessor writer = mock(SalesDailyReportWriteProcessor.class);
    private final JobExecution execution = mock(JobExecution.class);
    private final List<String> messages = new ArrayList<>();

    private SalesDailyAggregateJobProcessor handlerOf(boolean enabled, ZoneId zone, int recomputeDays) {
        return new SalesDailyAggregateJobProcessor(new SalesReportProperties(enabled, zone, recomputeDays, false), sources, writer, JsonMapper.builder().build(), CLOCK);
    }

    private static OrderSalesSummaryQueryResult orders(List<OrderSalesSummaryQueryResult.Product> products, boolean truncated) {
        return new OrderSalesSummaryQueryResult("v1",
            List.of(new OrderSalesSummaryQueryResult.Group("KRW", "DOMESTIC", 2, 50000, 3000, 53000, 0, 53000, 0, 0)), products, truncated);
    }

    private static OrderSalesSummaryQueryResult.Product product(long productId) {
        return new OrderSalesSummaryQueryResult.Product(productId, "KRW", "상품 " + productId, 1, 25000, 1);
    }

    private static PaymentApprovalSummaryQueryResult approvals() {
        return new PaymentApprovalSummaryQueryResult(List.of(new PaymentApprovalSummaryQueryResult.Group("KRW", "CARD", 2, 53000)));
    }

    @BeforeEach
    void setUp() {
        when(execution.jobId()).thenReturn(42L);
        when(execution.payloadJson()).thenReturn("{}");
        doAnswer(invocation -> {
            messages.add(invocation.getArgument(1));
            return null;
        }).when(execution).checkpoint(anyInt(), anyString());
        when(sources.summarizeOrders(any(), any())).thenReturn(orders(List.of(product(7301)), false));
        when(sources.summarizeApprovals(any(), any())).thenReturn(approvals());
        when(sources.findProductCategories(any())).thenReturn(List.of(new ProductCategoryQueryResult(7301, 1011, "저고리", 1001, "상의")));
    }

    private List<SalesDailyReport> writtenReports(int count) {
        ArgumentCaptor<SalesDailyReport> captor = ArgumentCaptor.forClass(SalesDailyReport.class);
        verify(writer, times(count)).replace(captor.capture());
        return captor.getAllValues();
    }

    @Test
    @DisplayName("기능 플래그가 꺼져 있으면 원천을 부르지 않고 재시도 없는 업무 실패로 끝난다")
    void disabledFailsWithoutCallingSources() {
        assertThatThrownBy(() -> handlerOf(false, SEOUL, 30).execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo("SALES_REPORT_DISABLED");
            assertThat(exception.isRetryable()).isFalse();
        });
        verifyNoInteractions(sources, writer);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "", " "})
    @DisplayName("정기 실행(빈 payload)은 매장 시간대 어제부터 거꾸로 recompute-days 일을, 그날 00:00 ~ 다음 날 00:00 의 UTC 창으로 부른다")
    void periodicRunCoversRecentDaysInStoreZone(String payload) {
        when(execution.payloadJson()).thenReturn(payload);

        JobOutcome outcome = handlerOf(true, SEOUL, 3).execute(execution);

        ArgumentCaptor<Instant> from = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> to = ArgumentCaptor.forClass(Instant.class);
        verify(sources, times(3)).summarizeOrders(from.capture(), to.capture());
        assertThat(from.getAllValues()).containsExactly(
            Instant.parse("2026-11-28T15:00:00Z"), Instant.parse("2026-11-27T15:00:00Z"), Instant.parse("2026-11-26T15:00:00Z"));
        assertThat(to.getAllValues()).containsExactly(
            Instant.parse("2026-11-29T15:00:00Z"), Instant.parse("2026-11-28T15:00:00Z"), Instant.parse("2026-11-27T15:00:00Z"));
        verify(sources).summarizeApprovals(Instant.parse("2026-11-28T15:00:00Z"), Instant.parse("2026-11-29T15:00:00Z"));
        assertThat(writtenReports(3)).extracting(SalesDailyReport::salesDate)
            .containsExactly(LocalDate.of(2026, 11, 29), LocalDate.of(2026, 11, 28), LocalDate.of(2026, 11, 27));
        assertThat(messages).containsExactly("1/3일 매출 집계 중", "2/3일 매출 집계 중", "3/3일 매출 집계 중");
        assertThat(outcome.resultJson())
            .isEqualTo("{\"processedDays\":3,\"truncatedDays\":0,\"fromDate\":\"2026-11-27\",\"toDate\":\"2026-11-29\"}");
    }

    @Test
    @DisplayName("payload 의 date 하루만 집계한다 — 서머타임이 끝나는 날(America/New_York 11-01)은 25시간 창이다")
    void singleDatePayloadUsesConfiguredZoneBoundaries() {
        when(execution.payloadJson()).thenReturn("{\"date\":\"2026-11-01\"}");

        handlerOf(true, ZoneId.of("America/New_York"), 30).execute(execution);

        verify(sources).summarizeOrders(Instant.parse("2026-11-01T04:00:00Z"), Instant.parse("2026-11-02T05:00:00Z"));
        verify(sources).summarizeApprovals(Instant.parse("2026-11-01T04:00:00Z"), Instant.parse("2026-11-02T05:00:00Z"));
        assertThat(writtenReports(1)).extracting(SalesDailyReport::salesDate).containsExactly(LocalDate.of(2026, 11, 1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"date\":\"2026-12-01\"}", "{\"date\":\"2026/11/01\"}", "{\"date\":20261101}", "{\"date\":\"2026-11-01\",\"x\":1}",
        "{\"day\":\"2026-11-01\"}", "[]", "null", "{not json"})
    @DisplayName("오늘(매장 시간대) 이후 날짜 · 형식 오류 · 모르는 칸은 재시도 없는 PAYLOAD_INVALID 다")
    void invalidPayloadFailsWithoutRetry(String payload) {
        when(execution.payloadJson()).thenReturn(payload);

        assertThatThrownBy(() -> handlerOf(true, SEOUL, 30).execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo("SALES_REPORT_PAYLOAD_INVALID");
            assertThat(exception.isRetryable()).isFalse();
        });
        verifyNoInteractions(sources, writer);
    }

    @Test
    @DisplayName("오늘 날짜(매장 시간대 11-30)는 받는다 — UTC 로는 아직 11-29 다")
    void todayInStoreZoneIsAccepted() {
        when(execution.payloadJson()).thenReturn("{\"date\":\"2026-11-30\"}");

        handlerOf(true, SEOUL, 30).execute(execution);

        assertThat(writtenReports(1)).extracting(SalesDailyReport::salesDate).containsExactly(LocalDate.of(2026, 11, 30));
    }

    @Test
    @DisplayName("상품 아이디를 100개씩(중복 제거) 나눠 묻고, 응답에 없는 상품은 미분류(카테고리 칸 null)로 남긴다")
    void categoriesAreFetchedInChunksAndMissingOnesAreUnclassified() {
        when(execution.payloadJson()).thenReturn("{\"date\":\"2026-11-29\"}");
        List<OrderSalesSummaryQueryResult.Product> products = new ArrayList<>(LongStream.rangeClosed(1, 250).mapToObj(SalesDailyAggregateJobProcessorTest::product).toList());
        products.add(new OrderSalesSummaryQueryResult.Product(1, "USD", "상품 1", 1, 2000, 1));
        when(sources.summarizeOrders(any(), any())).thenReturn(orders(products, true));
        when(sources.findProductCategories(any())).thenReturn(List.of(new ProductCategoryQueryResult(1, 1011, "저고리", 1001, "상의")));

        JobOutcome outcome = handlerOf(true, SEOUL, 30).execute(execution);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> chunks = ArgumentCaptor.forClass(List.class);
        verify(sources, times(3)).findProductCategories(chunks.capture());
        assertThat(chunks.getAllValues()).extracting(List::size).containsExactly(100, 100, 50);
        assertThat(chunks.getAllValues().get(0).get(0)).isEqualTo(1L);

        SalesDailyReport report = writtenReports(1).get(0);
        assertThat(report.productsTruncated()).isTrue();
        assertThat(report.definitionVersion()).isEqualTo("v1");
        assertThat(report.products()).hasSize(251);
        assertThat(report.products()).filteredOn(row -> row.productId() == 1)
            .allSatisfy(row -> assertThat(row.categoryName()).isEqualTo("저고리"))
            .extracting(SalesDailyReport.Product::currency).containsExactly("KRW", "USD");
        assertThat(report.products()).filteredOn(row -> row.productId() == 2).singleElement()
            .satisfies(row -> assertThat(row.classified()).isFalse());
        assertThat(report.summaries()).containsExactly(new SalesDailyReport.Summary("KRW", "DOMESTIC", 2, 50000, 3000, 53000, 0, 53000, 0, 0));
        assertThat(report.paymentMethods()).containsExactly(new SalesDailyReport.PaymentMethod("KRW", "CARD", 2, 53000));
        assertThat(report.aggregatedAt()).isEqualTo(CLOCK.instant());
        assertThat(outcome.resultJson()).contains("\"truncatedDays\":1");
    }

    @Test
    @DisplayName("상품 행이 없으면 카테고리를 묻지 않는다")
    void noProductsMeansNoCategoryCall() {
        when(execution.payloadJson()).thenReturn("{\"date\":\"2026-11-29\"}");
        when(sources.summarizeOrders(any(), any())).thenReturn(orders(List.of(), false));

        handlerOf(true, SEOUL, 30).execute(execution);

        verify(sources, never()).findProductCategories(any());
        assertThat(writtenReports(1).get(0).products()).isEmpty();
    }

    @Test
    @DisplayName("원천 장애는 재시도 가능, 형식 이상은 재시도 불가로 옮기고 — 앞서 끝낸 날짜는 이미 저장돼 있다")
    void remoteFailuresKeepTheirRetryClassification() {
        when(sources.summarizeApprovals(any(), any())).thenReturn(approvals()).thenThrow(SalesReportRemoteFailure.unavailable());

        assertThatThrownBy(() -> handlerOf(true, SEOUL, 3).execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo("SALES_REPORT_SOURCE_UNAVAILABLE");
            assertThat(exception.isRetryable()).isTrue();
        });
        assertThat(writtenReports(1)).extracting(SalesDailyReport::salesDate).containsExactly(LocalDate.of(2026, 11, 29));

        when(sources.summarizeOrders(any(), any())).thenThrow(SalesReportRemoteFailure.invalid());
        assertThatThrownBy(() -> handlerOf(true, SEOUL, 3).execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo("SALES_REPORT_SOURCE_INVALID");
            assertThat(exception.isRetryable()).isFalse();
        });
    }

    @Test
    @DisplayName("취소 요청이 오면 다음 날짜로 가지 않고 중단 신호를 그대로 내보낸다")
    void cancelRequestStopsBeforeNextDay() {
        doAnswer(invocation -> {
            if (messages.size() == 1) {
                throw new JobCancelledException(JobCancelledException.Reason.CANCEL_REQUESTED);
            }
            messages.add(invocation.getArgument(1));
            return null;
        }).when(execution).checkpoint(anyInt(), anyString());

        assertThatThrownBy(() -> handlerOf(true, SEOUL, 3).execute(execution)).isInstanceOf(JobCancelledException.class);
        assertThat(writtenReports(1)).extracting(SalesDailyReport::salesDate).containsExactly(LocalDate.of(2026, 11, 29));
    }

    @Test
    @DisplayName("원천을 읽는 동안 취소가 오면 그 날짜를 쓰지 않는다")
    void cancelDuringCollectionSkipsWrite() {
        when(execution.isCancelRequested()).thenReturn(true);
        doAnswer(invocation -> {
            if (!messages.isEmpty()) {
                throw new JobCancelledException(JobCancelledException.Reason.CANCEL_REQUESTED);
            }
            messages.add(invocation.getArgument(1));
            return null;
        }).when(execution).checkpoint(anyInt(), anyString());

        assertThatThrownBy(() -> handlerOf(true, SEOUL, 3).execute(execution)).isInstanceOf(JobCancelledException.class);
        verify(sources).summarizeOrders(any(), any());
        verifyNoInteractions(writer);
    }

    @Test
    @DisplayName("작업 엔진 기동 검증을 통과한다 — REPORT_READ, 실행 상한 20분 · 시도 3회 · 리스 5분(기본) · 인스턴스당 1건")
    void passesEngineValidationWithIntendedOptions() {
        SalesDailyAggregateJobProcessor salesHandler = handlerOf(false, SEOUL, 30);
        JobHandlerProcessor registry = new JobHandlerProcessor(handlers(handler("REPORT_EXPORT"), salesHandler), properties());

        var registered = registry.find("SALES_DAILY_AGGREGATE").orElseThrow();

        assertThat(registered.permission()).isEqualTo(AdminPermission.REPORT_READ);
        assertThat(registered.options()).isEqualTo(new JobHandlerOptions(Duration.ofMinutes(5), 3, Duration.ofMinutes(20), 1));
        assertThat(registry.readableTypes(Set.of(AdminPermission.REPORT_READ))).contains("SALES_DAILY_AGGREGATE");
        assertThat(salesHandler.failureNotice("SALES_REPORT_SOURCE_UNAVAILABLE")).isNotBlank();
        assertThat(salesHandler.failureNotice("UNKNOWN_CODE")).isNull();
    }

    @Test
    @DisplayName("실행 상한(20분)은 설정 상한 62일 × 날짜당 최악(서버 상한 order 5초 + payment 2초 + product 10회 × 1초)보다 길다")
    void maxRunDurationCoversConfiguredWorstCase() {
        Duration perDay = Duration.ofSeconds(5 + 2 + 10);

        assertThat(SalesDailyAggregateJobProcessor.MAX_RUN_DURATION).isGreaterThan(perDay.multipliedBy(SalesReportProperties.MAX_RECOMPUTE_DAYS));
    }

    @Test
    @DisplayName("application.yml 주석 예시(DAILY 06:00 Asia/Seoul · 빈 payload)는 플래너 스케줄 검증을 통과한다")
    void documentedScheduleExampleIsValid() {
        assertThatCode(() -> new JobProperties.Planner.Schedule("SALES_DAILY_AGGREGATE", JobProperties.Planner.Cadence.DAILY, LocalTime.of(6, 0),
            SEOUL, null, null, "{}", 0)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("recompute-days 는 1 ~ 62, 비우면 30, 시간대가 없으면 기동하지 않는다")
    void propertiesValidateRange() {
        assertThat(new SalesReportProperties(false, SEOUL, null, false).recomputeDays()).isEqualTo(30);
        assertThatThrownBy(() -> new SalesReportProperties(false, SEOUL, 0, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SalesReportProperties(false, SEOUL, 63, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SalesReportProperties(false, null, 30, false)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new SalesReportProperties(false, SEOUL, 62, false).recomputeDays()).isEqualTo(62);
    }
}
