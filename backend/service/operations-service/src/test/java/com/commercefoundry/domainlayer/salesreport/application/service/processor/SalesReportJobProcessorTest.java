package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static com.commercefoundry.domainlayer.job.support.JobFixtures.handler;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.handlers;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor.GenerationRows;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 매출 리포트 핸들러 — 저장소 Processor · 이벤트 발행은 mock 이다.
 * 시계는 2026-11-29T16:30Z = Asia/Seoul 2026-11-30(월) 01:30 이라 어제는 11-29(일), 지난주는 11-23 ~ 11-29, 지난달은 10월이다.
 */
class SalesReportJobProcessorTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T16:30:00Z"), ZoneOffset.UTC);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 30);
    private static final LocalDate WEEK_START = LocalDate.of(2026, 11, 23);
    private static final LocalDate WEEK_END = LocalDate.of(2026, 11, 29);
    private static final SalesReportPeriod WEEK = new SalesReportPeriod(SalesReportPeriod.Type.WEEKLY, WEEK_START, WEEK_END);

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final SalesReportStoreProcessor store = mock(SalesReportStoreProcessor.class);
    private final JobExecution execution = mock(JobExecution.class);

    private SalesReportJobProcessor handlerOf(boolean enabled) {
        return handlerOf(enabled, true);
    }

    private SalesReportJobProcessor handlerOf(boolean enabled, boolean dailyTrendEnabled) {
        return new SalesReportJobProcessor(new SalesReportProperties(enabled, SEOUL, 30, dailyTrendEnabled), store,
            new SnowflakeIdGenerator(1, 1), mapper, CLOCK);
    }

    private static SalesDailyRowsQueryResult empty() {
        return new SalesDailyRowsQueryResult(List.of(), List.of(), List.of(), List.of());
    }

    private static SalesDailyRowsQueryResult.Summary storedNetSummary(LocalDate date, long amount) {
        return new SalesDailyRowsQueryResult.Summary(date, "KRW", "DOMESTIC", 1, amount, 0, amount, 0, 0, "v1");
    }

    @BeforeEach
    void setUp() {
        when(execution.jobId()).thenReturn(42L);
        when(store.save(any(), anyBoolean())).thenAnswer(invocation -> invocation.getArgument(0));
        when(store.readGenerationRows(any())).thenReturn(new GenerationRows(empty(), List.of()));
    }

    private SalesReport savedReport() {
        ArgumentCaptor<SalesReport> captor = ArgumentCaptor.forClass(SalesReport.class);
        verify(store).save(captor.capture(), eq(false));
        return captor.getValue();
    }

    private JsonNode savedResult() {
        return mapper.readTree(savedReport().resultJson());
    }

    private void assertPayloadInvalid(String payloadJson) {
        when(execution.payloadJson()).thenReturn(payloadJson);
        assertThatThrownBy(() -> handlerOf(true).execute(execution)).as(payloadJson).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo("SALES_REPORT_PAYLOAD_INVALID");
            assertThat(exception.isRetryable()).isFalse();
        });
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"false", "true"})
    @DisplayName("일별 추이 설정이 없거나 false면 끄고 true에서만 켠다")
    void bindsDailyTrendFlag(String configured) {
        var source = new MapConfigurationPropertySource(Map.of("operations.sales-report.enabled", "true", "operations.sales-report.zone", SEOUL.getId()));
        if (configured != null) {
            source.put("operations.sales-report.daily-trend-enabled", configured);
        }

        SalesReportProperties bound = new Binder(source).bindOrCreate("operations.sales-report", SalesReportProperties.class);

        assertThat(bound.dailyTrendEnabled()).isEqualTo("true".equals(configured));
    }

    @Nested
    @DisplayName("기간 계산")
    class Periods {

        @Test
        @DisplayName("date 가 속한 기간 — 일간은 그날, 주간은 월 ~ 일, 월간은 1일 ~ 말일(윤년 2월 포함)")
        void containing() {
            assertThat(SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, LocalDate.of(2026, 11, 18)))
                .isEqualTo(new SalesReportPeriod(SalesReportPeriod.Type.DAILY, LocalDate.of(2026, 11, 18), LocalDate.of(2026, 11, 18)));
            assertThat(SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, WEEK_END).startDate()).isEqualTo(WEEK_START);
            assertThat(SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, WEEK_START).endDate()).isEqualTo(WEEK_END);
            assertThat(SalesReportPeriod.containing(SalesReportPeriod.Type.MONTHLY, LocalDate.of(2028, 2, 10)))
                .isEqualTo(new SalesReportPeriod(SalesReportPeriod.Type.MONTHLY, LocalDate.of(2028, 2, 1), LocalDate.of(2028, 2, 29)));
            assertThat(SalesReportPeriod.containing(SalesReportPeriod.Type.MONTHLY, LocalDate.of(2026, 2, 10)).endDate()).isEqualTo(LocalDate.of(2026, 2, 28));
        }

        @Test
        @DisplayName("오늘 바로 앞에 끝난 기간 — 연말을 넘어도 어제 · 지난주 · 지난달이다")
        void latestFinished() {
            LocalDate newYear = LocalDate.of(2027, 1, 1);
            assertThat(SalesReportPeriod.latestFinished(SalesReportPeriod.Type.DAILY, newYear).startDate()).isEqualTo(LocalDate.of(2026, 12, 31));
            assertThat(SalesReportPeriod.latestFinished(SalesReportPeriod.Type.WEEKLY, newYear))
                .isEqualTo(new SalesReportPeriod(SalesReportPeriod.Type.WEEKLY, LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 27)));
            assertThat(SalesReportPeriod.latestFinished(SalesReportPeriod.Type.MONTHLY, LocalDate.of(2027, 1, 15)))
                .isEqualTo(new SalesReportPeriod(SalesReportPeriod.Type.MONTHLY, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)));
            assertThat(SalesReportPeriod.latestFinished(SalesReportPeriod.Type.WEEKLY, TODAY).startDate()).isEqualTo(WEEK_START);
            assertThat(SalesReportPeriod.latestFinished(SalesReportPeriod.Type.WEEKLY, TODAY).startDate().getDayOfWeek()).isEqualTo(DayOfWeek.MONDAY);
        }

        @Test
        @DisplayName("직전 기간은 같은 단위의 바로 앞 — 월간은 달력 월이라 길이가 다를 수 있다")
        void previous() {
            assertThat(SalesReportPeriod.containing(SalesReportPeriod.Type.MONTHLY, LocalDate.of(2026, 3, 5)).previous())
                .isEqualTo(new SalesReportPeriod(SalesReportPeriod.Type.MONTHLY, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28)));
            assertThat(SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, WEEK_START).previous().startDate()).isEqualTo(LocalDate.of(2026, 11, 16));
            assertThat(SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, LocalDate.of(2027, 1, 1)).previous().startDate())
                .isEqualTo(LocalDate.of(2026, 12, 31));
            assertThat(SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, WEEK_START).dates()).hasSize(7).startsWith(WEEK_START).endsWith(WEEK_END);
        }

        @Test
        @DisplayName("종료일이 오늘보다 앞서야 끝난 기간이고, 종료일이 시작일보다 앞서면 만들 수 없다")
        void finishedAndInvalidRange() {
            assertThat(new SalesReportPeriod(SalesReportPeriod.Type.DAILY, WEEK_END, WEEK_END).isFinishedBefore(TODAY)).isTrue();
            assertThat(new SalesReportPeriod(SalesReportPeriod.Type.DAILY, TODAY, TODAY).isFinishedBefore(TODAY)).isFalse();
            assertThatThrownBy(() -> new SalesReportPeriod(SalesReportPeriod.Type.DAILY, TODAY, WEEK_END)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("payload")
    class Payload {

        @Test
        @DisplayName("생성 시각은 일별 행을 읽기 직전이다 — 읽은 뒤 멈췄다 늦게 저장해도 언제의 행인지 알 수 있다")
        void generatedAtIsTakenBeforeReading() {
            AtomicReference<Instant> now = new AtomicReference<>(CLOCK.instant());
            when(execution.payloadJson()).thenReturn("{\"period\":\"WEEKLY\"}");
            when(store.readGenerationRows(any())).thenAnswer(invocation -> {
                now.set(now.get().plusSeconds(600));
                return new GenerationRows(empty(), List.of());
            });

            new SalesReportJobProcessor(new SalesReportProperties(true, SEOUL, 30, true), store, new SnowflakeIdGenerator(1, 1), mapper,
                ((InstantSource) now::get).withZone(ZoneOffset.UTC)).execute(execution);

            assertThat(savedReport().generatedAt()).isEqualTo(CLOCK.instant());
        }

        @Test
        @DisplayName("date 가 없으면 정기 생성이고 매장 시간대 지난주를 만든다 — 저장과 작은 작업 결과")
        void scheduledWeekly() {
            when(execution.payloadJson()).thenReturn("{\"period\":\"WEEKLY\"}");

            JobOutcome outcome = handlerOf(true).execute(execution);

            SalesReport report = savedReport();
            assertThat(report.period()).isEqualTo(new SalesReportPeriod(SalesReportPeriod.Type.WEEKLY, WEEK_START, WEEK_END));
            assertThat(report.source()).isEqualTo(SalesReport.Source.SCHEDULED);
            assertThat(report.jobId()).isEqualTo(42L);
            assertThat(report.definitionVersion()).isEqualTo("v2");
            assertThat(report.generatedAt()).isEqualTo(CLOCK.instant());
            verify(store).readGenerationRows(WEEK);
            JsonNode result = mapper.readTree(outcome.resultJson());
            assertThat(result.path("reportId").asString()).isEqualTo(Long.toString(report.id()));
            assertThat(result.path("startDate").asString()).isEqualTo("2026-11-23");
            assertThat(result.path("missingDateCount").asInt()).isEqualTo(7);
            assertThat(result.has("currencies")).isFalse();
        }

        @Test
        @DisplayName("어드민 요청 payload(date · source)는 그 날짜가 속한 기간의 요청 생성이다")
        void requestedMonthly() {
            LocalDate first = LocalDate.of(2026, 2, 1);
            LocalDate last = LocalDate.of(2026, 2, 28);
            when(execution.payloadJson()).thenReturn("{\"period\":\"MONTHLY\",\"date\":\"2026-02-01\",\"source\":\"REQUESTED\"}");
            var current = new SalesDailyRowsQueryResult(
                List.of(storedNetSummary(last, 200), storedNetSummary(first, 100)), List.of(), List.of(), List.of());
            when(store.readGenerationRows(new SalesReportPeriod(SalesReportPeriod.Type.MONTHLY, first, last)))
                .thenReturn(new GenerationRows(current, List.of()));

            handlerOf(true).execute(execution);

            SalesReport report = savedReport();
            assertThat(report.period()).isEqualTo(new SalesReportPeriod(SalesReportPeriod.Type.MONTHLY, first, last));
            assertThat(mapper.readTree(report.resultJson()).path("currencies").get(0).path("dailyNetSales")).isEqualTo(mapper.readTree("""
                [{"date":"2026-02-01","netAmount":100},{"date":"2026-02-28","netAmount":200}]
                """));
            assertThat(report.source()).isEqualTo(SalesReport.Source.REQUESTED);
        }

        @Test
        @DisplayName("일간 기본값은 매장 시간대 어제다 (UTC 날짜로는 하루 어긋난다)")
        void scheduledDailyIsYesterdayInStoreZone() {
            when(execution.payloadJson()).thenReturn("{\"period\":\"DAILY\"}");
            var current = new SalesDailyRowsQueryResult(List.of(storedNetSummary(WEEK_END, 200)), List.of(), List.of(), List.of());
            when(store.readGenerationRows(SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, WEEK_END)))
                .thenReturn(new GenerationRows(current, List.of()));

            handlerOf(true).execute(execution);

            SalesReport report = savedReport();
            assertThat(report.period().startDate()).isEqualTo(WEEK_END);
            JsonNode result = mapper.readTree(report.resultJson());
            assertThat(result.path("zone").asString()).isEqualTo("Asia/Seoul");
            assertThat(result.path("currencies").get(0).path("dailyNetSales")).isEqualTo(mapper.readTree("""
                [{"date":"2026-11-29","netAmount":200}]
                """));
        }

        @ParameterizedTest
        @ValueSource(strings = {
            "{\"period\":\"DAILY\",\"date\":\"2026-11-30\"}",
            "{\"period\":\"DAILY\",\"date\":\"2026-12-01\"}",
            "{\"period\":\"WEEKLY\",\"date\":\"2026-11-30\"}",
            "{\"period\":\"MONTHLY\",\"date\":\"2026-11-02\"}"
        })
        @DisplayName("오늘 · 미래 · 끝나지 않은 기간은 재시도 없는 실패이고 저장하지 않는다")
        void unfinishedPeriodIsRejected(String payloadJson) {
            assertPayloadInvalid(payloadJson);
            verifyNoInteractions(store);
        }

        @ParameterizedTest
        @ValueSource(strings = {
            "{}", "", "not json", "[]", "{\"period\":\"YEARLY\"}", "{\"period\":1}", "{\"period\":\"DAILY\",\"date\":\"2026/11/01\"}",
            "{\"period\":\"DAILY\",\"date\":20261101}", "{\"period\":\"DAILY\",\"extra\":true}", "{\"period\":\"DAILY\",\"source\":\"SCHEDULED\"}"
        })
        @DisplayName("형식이 틀린 payload 는 재시도 없는 실패다")
        void malformedPayloadIsRejected(String payloadJson) {
            assertPayloadInvalid(payloadJson);
        }

        @Test
        @DisplayName("기능 플래그가 꺼져 있으면 읽지 않고 재시도 없는 업무 실패로 끝난다")
        void disabledFailsWithoutReading() {
            when(execution.payloadJson()).thenReturn("{\"period\":\"DAILY\"}");

            assertThatThrownBy(() -> handlerOf(false).execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo("SALES_REPORT_DISABLED");
                assertThat(exception.isRetryable()).isFalse();
            });
            verifyNoInteractions(store);
        }

        @Test
        @DisplayName("작업 엔진 기동 검증을 통과하고 REPORT_READ 로 읽힌다 · 운영자 안내 문구가 있다")
        void registersWithEngine() {
            SalesReportJobProcessor salesReportHandler = handlerOf(true);
            JobHandlerProcessor registry = new JobHandlerProcessor(handlers(handler("REPORT_EXPORT"), salesReportHandler), properties());

            assertThat(registry.find("SALES_REPORT").orElseThrow().permission()).isEqualTo(AdminPermission.REPORT_READ);
            assertThat(registry.readableTypes(Set.of(AdminPermission.REPORT_READ))).contains("SALES_REPORT");
            assertThat(salesReportHandler.options().maxRunDuration()).isEqualTo(Duration.ofMinutes(5));
            assertThat(salesReportHandler.failureNotice("SALES_REPORT_DISABLED")).isEqualTo("매출 리포트가 꺼져 있습니다.");
            assertThat(salesReportHandler.failureNotice("SALES_REPORT_PAYLOAD_INVALID")).contains("끝나지 않은 기간");
            assertThat(salesReportHandler.failureNotice("UNKNOWN")).isNull();
        }

        @Test
        @DisplayName("application.yml 주석 예시 — 같은 종류라도 주기 · 시각이 다른 일간 07:00 · 주간 월 07:30 · 월간 1일 08:00 은 함께 둘 수 있다")
        void documentedSchedulesAreDistinctSlots() {
            List<JobProperties.Planner.Schedule> schedules = List.of(
                new JobProperties.Planner.Schedule("SALES_REPORT", JobProperties.Planner.Cadence.DAILY, LocalTime.of(7, 0), SEOUL, null, null,
                    "{\"period\":\"DAILY\"}", 0),
                new JobProperties.Planner.Schedule("SALES_REPORT", JobProperties.Planner.Cadence.WEEKLY, LocalTime.of(7, 30), SEOUL, DayOfWeek.MONDAY, null,
                    "{\"period\":\"WEEKLY\"}", 0),
                new JobProperties.Planner.Schedule("SALES_REPORT", JobProperties.Planner.Cadence.MONTHLY, LocalTime.of(8, 0), SEOUL, null, 1,
                    "{\"period\":\"MONTHLY\"}", 0));

            assertThatCode(() -> new JobProperties.Planner(true, Duration.ofMinutes(1), Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofDays(32),
                schedules)).doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("합산")
    class Totals {

        private static SalesDailyRowsQueryResult.Summary summary(LocalDate day, String currency, String scope, long orders, long gross, long refunded,
                                                                 long cancellations, long returns) {
            return new SalesDailyRowsQueryResult.Summary(day, currency, scope, orders, gross, refunded, gross - refunded, cancellations, returns, "v1");
        }

        private static SalesDailyRowsQueryResult.ProductTotal product(String currency, long productId, String name, Long rootId, String rootName, long quantity,
                                                                      long lineAmount, LocalDate lastDay) {
            return new SalesDailyRowsQueryResult.ProductTotal(currency, productId, name, rootId, rootName, quantity, lineAmount, quantity, lastDay);
        }

        private static SalesDailyRowsQueryResult weekRows() {
            List<SalesDailyRowsQueryResult.ProductTotal> products = new ArrayList<>(List.of(
                product("KRW", 2, "저고리", 1001L, "상의", 1, 12000, WEEK_START),
                product("KRW", 1, "옛 이름", 1001L, "상의", 1, 5000, WEEK_START),
                product("KRW", 1, "새 이름", 1002L, "하의", 2, 6000, LocalDate.of(2026, 11, 25)),
                product("KRW", 3, "배자", 1001L, "상의", 1, 11000, WEEK_START)));
            for (long productId = 4; productId <= 11; productId++) {
                products.add(product("KRW", productId, "상품 " + productId, 1001L, "상의", 1, (13 - productId) * 1000, WEEK_START));
            }
            products.add(product("KRW", 12, "미분류 상품", null, null, 1, 1000, WEEK_START));
            products.add(product("USD", 50, "Hanbok", null, null, 2, 9000, LocalDate.of(2026, 11, 25)));
            return new SalesDailyRowsQueryResult(
                List.of(summary(WEEK_START, "KRW", "DOMESTIC", 3, 100000, 10000, 1, 0),
                    summary(LocalDate.of(2026, 11, 24), "KRW", "INTERNATIONAL", 1, 30002, 0, 0, 1),
                    summary(LocalDate.of(2026, 11, 25), "USD", "INTERNATIONAL", 3, 10000, 0, 0, 0)),
                products,
                List.of(new SalesDailyRowsQueryResult.PaymentMethod(WEEK_START, "KRW", "CARD", 2, 100000),
                    new SalesDailyRowsQueryResult.PaymentMethod(LocalDate.of(2026, 11, 24), "KRW", "CARD", 1, 30002),
                    new SalesDailyRowsQueryResult.PaymentMethod(LocalDate.of(2026, 11, 26), "KRW", "KAKAOPAY", 1, 5000),
                    new SalesDailyRowsQueryResult.PaymentMethod(LocalDate.of(2026, 11, 25), "USD", "PAYPAL", 3, 10000)),
                List.of(LocalDate.of(2026, 11, 24)));
        }

        private JsonNode generateWeek(SalesDailyRowsQueryResult current, List<SalesDailyRowsQueryResult.Summary> previous) {
            when(execution.payloadJson()).thenReturn("{\"period\":\"WEEKLY\"}");
            when(store.readGenerationRows(WEEK)).thenReturn(new GenerationRows(current, previous));
            handlerOf(true).execute(execution);
            return savedResult();
        }

        @Test
        @DisplayName("통화를 나눠 합하고 객단가는 최소 단위 반올림, 취소율 · 반품률은 주문 수 대비, 국내 · 해외를 나눈다")
        void totalsPerCurrency() {
            JsonNode result = generateWeek(weekRows(), List.of(summary(LocalDate.of(2026, 11, 20), "KRW", "DOMESTIC", 2, 100000, 0, 0, 0)));

            assertThat(result.path("currencies")).hasSize(2);
            JsonNode krw = result.path("currencies").get(0);
            assertThat(krw.path("currency").asString()).isEqualTo("KRW");
            JsonNode totals = krw.path("totals");
            assertThat(totals.path("orderCount").asLong()).isEqualTo(4);
            assertThat(totals.path("grossAmount").asLong()).isEqualTo(130002);
            assertThat(totals.path("refundedAmount").asLong()).isEqualTo(10000);
            assertThat(totals.path("netAmount").asLong()).isEqualTo(120002);
            assertThat(totals.path("averageOrderAmount").asLong()).as("130002 / 4 = 32500.5 → 32501").isEqualTo(32501);
            assertThat(totals.path("cancellationRate").decimalValue()).isEqualByComparingTo("0.25");
            assertThat(totals.path("returnRate").decimalValue()).isEqualByComparingTo("0.25");
            assertThat(krw.path("shippingScopes")).hasSize(2);
            assertThat(krw.path("shippingScopes").get(0).path("shippingScope").asString()).isEqualTo("DOMESTIC");
            assertThat(krw.path("shippingScopes").get(1).path("grossAmount").asLong()).isEqualTo(30002);

            JsonNode usd = result.path("currencies").get(1);
            assertThat(usd.path("currency").asString()).isEqualTo("USD");
            assertThat(usd.path("totals").path("grossAmount").asLong()).isEqualTo(10000);
            assertThat(usd.path("totals").path("averageOrderAmount").asLong()).as("10000 / 3 = 3333.3 → 3333").isEqualTo(3333);
            assertThat(usd.path("totals").path("cancellationRate").decimalValue()).isEqualByComparingTo("0");
        }

        @Test
        @DisplayName("통화별 날짜를 정렬하고 같은 날 배송 범위를 합친다. 실제 0은 저장하며 요약 없는 날에는 금액을 만들지 않는다")
        void dailyNetSalesFromStoredSummaries() {
            long largeUsdCents = 9_007_199_254_740_991L;
            var rows = new SalesDailyRowsQueryResult(
                List.of(summary(WEEK_END, "KRW", "DOMESTIC", 1, 900, 900, 0, 1),
                    summary(WEEK_START, "USD", "INTERNATIONAL", 1, largeUsdCents, 0, 0, 0),
                    summary(WEEK_START, "KRW", "INTERNATIONAL", 1, 801, 501, 0, 1),
                    summary(WEEK_START, "KRW", "DOMESTIC", 1, 800, 100, 0, 0)),
                List.of(),
                List.of(new SalesDailyRowsQueryResult.PaymentMethod(WEEK_START.plusDays(1), "USD", "PAYPAL", 1, 700)),
                List.of(WEEK_START));
            JsonNode result = generateWeek(rows, List.of());

            JsonNode krw = result.path("currencies").get(0);
            JsonNode usd = result.path("currencies").get(1);
            assertThat(krw.path("currency").asString()).isEqualTo("KRW");
            assertThat(krw.path("dailyNetSales")).isEqualTo(mapper.readTree("""
                [{"date":"2026-11-23","netAmount":1000},{"date":"2026-11-29","netAmount":0}]
                """));
            assertThat(krw.path("totals").path("netAmount").asLong()).isEqualTo(1000);
            assertThat(usd.path("currency").asString()).isEqualTo("USD");
            assertThat(usd.path("dailyNetSales")).hasSize(1);
            JsonNode usdPoint = usd.path("dailyNetSales").get(0);
            assertThat(usdPoint.path("date").asString()).isEqualTo(WEEK_START.toString());
            assertThat(usdPoint.path("netAmount").isIntegralNumber()).isTrue();
            assertThat(usdPoint.path("netAmount").asLong()).isEqualTo(largeUsdCents);
            assertThat(usd.path("totals").path("netAmount").asLong()).isEqualTo(largeUsdCents);
            assertThat(result.path("missingDates")).isEqualTo(mapper.readTree("""
                ["2026-11-25","2026-11-26","2026-11-27","2026-11-28"]
                """));
            assertThat(result.path("truncatedDates")).isEqualTo(mapper.readTree("[\"2026-11-23\"]"));
            verify(store).readGenerationRows(WEEK);
        }

        @Test
        @DisplayName("가드를 켜면 v2에 일별 순매출만 추가하고 가드를 끄면 기존 v1 JSON을 저장한다")
        void dailyTrendFlagSelectsVersionAndLeavesExistingFieldsUnchanged() {
            when(execution.payloadJson()).thenReturn("{\"period\":\"WEEKLY\"}");
            var previous = List.of(summary(WEEK_START.minusWeeks(1), "KRW", "DOMESTIC", 2, 100000, 0, 0, 0));
            when(store.readGenerationRows(WEEK)).thenReturn(new GenerationRows(weekRows(), previous));

            handlerOf(true, false).execute(execution);
            handlerOf(true, true).execute(execution);

            ArgumentCaptor<SalesReport> captor = ArgumentCaptor.forClass(SalesReport.class);
            verify(store, times(2)).save(captor.capture(), eq(false));
            SalesReport legacy = captor.getAllValues().get(0);
            SalesReport trend = captor.getAllValues().get(1);
            assertThat(legacy.definitionVersion()).isEqualTo("v1");
            assertThat(trend.definitionVersion()).isEqualTo("v2");
            JsonNode legacyResult = mapper.readTree(legacy.resultJson());
            JsonNode trendResult = mapper.readTree(trend.resultJson());
            for (JsonNode section : legacyResult.path("currencies")) {
                assertThat(section.has("dailyNetSales")).isFalse();
            }
            for (JsonNode section : trendResult.path("currencies")) {
                assertThat(section.path("dailyNetSales").isArray()).isTrue();
                ((ObjectNode) section).remove("dailyNetSales");
            }
            assertThat(trendResult).isEqualTo(legacyResult);
        }

        private void prepareDailyNetSalesOverflow() {
            when(execution.payloadJson()).thenReturn("{\"period\":\"WEEKLY\"}");
            var current = new SalesDailyRowsQueryResult(
                List.of(summary(WEEK_START, "KRW", "DOMESTIC", 1, Long.MAX_VALUE, 0, 0, 0),
                    summary(WEEK_START, "KRW", "INTERNATIONAL", 1, 1, 0, 0, 0)),
                List.of(), List.of(), List.of());
            when(store.readGenerationRows(WEEK)).thenReturn(new GenerationRows(current, List.of()));
        }

        @Test
        @DisplayName("가드가 꺼져 있으면 일별 합산 범위를 넘는 원천 값에도 v1을 저장한다")
        void dailyNetSalesOverflowDoesNotFailLegacyGeneration() {
            prepareDailyNetSalesOverflow();

            handlerOf(true, false).execute(execution);

            SalesReport report = savedReport();
            assertThat(report.definitionVersion()).isEqualTo("v1");
            assertThat(mapper.readTree(report.resultJson()).path("currencies").get(0).has("dailyNetSales")).isFalse();
        }

        @Test
        @DisplayName("가드가 켜졌고 일별 순매출 합이 long 범위를 넘으면 재시도 없이 실패하고 저장하지 않는다")
        void dailyNetSalesOverflowFailsBeforeSaving() {
            prepareDailyNetSalesOverflow();
            SalesReportJobProcessor handler = handlerOf(true);

            assertThatThrownBy(() -> handler.execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo("SALES_REPORT_DAILY_NET_AMOUNT_OVERFLOW");
                assertThat(exception.isRetryable()).isFalse();
                assertThat(handler.failureNotice(exception.getErrorCode())).contains("일별 순매출", "금액 범위");
            });
            verify(store, never()).save(any(), anyBoolean());
        }

        @Test
        @DisplayName("같은 통화·결제수단의 기간 승인 건수가 long 범위를 넘으면 재시도 없이 실패하고 저장하지 않는다")
        void paymentMethodApprovalCountOverflowFailsBeforeSaving() {
            assertPaymentMethodTotalOverflow(Long.MAX_VALUE, 1);
        }

        @Test
        @DisplayName("같은 통화·결제수단의 기간 승인 원금이 long 범위를 넘으면 재시도 없이 실패하고 저장하지 않는다")
        void paymentMethodGrossApprovedAmountOverflowFailsBeforeSaving() {
            assertPaymentMethodTotalOverflow(1, Long.MAX_VALUE);
        }

        private void assertPaymentMethodTotalOverflow(long approvalCount, long grossApprovedAmount) {
            when(execution.payloadJson()).thenReturn("{\"period\":\"WEEKLY\"}");
            var current = new SalesDailyRowsQueryResult(List.of(), List.of(), List.of(
                new SalesDailyRowsQueryResult.PaymentMethod(WEEK_START, "KRW", "CARD", approvalCount, grossApprovedAmount),
                new SalesDailyRowsQueryResult.PaymentMethod(WEEK_END, "KRW", "CARD", 1, 1)), List.of());
            when(store.readGenerationRows(WEEK)).thenReturn(new GenerationRows(current, List.of()));

            assertThatThrownBy(() -> handlerOf(true).execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo("SALES_REPORT_PAYMENT_METHOD_TOTAL_OVERFLOW");
                assertThat(exception.isRetryable()).isFalse();
            });
            verify(store, never()).save(any(), anyBoolean());
        }

        @Test
        @DisplayName("결제수단 승인 합계는 long 최댓값을 저장하고 다른 통화 또는 수단의 값과 섞지 않는다")
        void paymentMethodTotalsAllowLongMaxValuePerCurrencyAndMethod() {
            var rows = new SalesDailyRowsQueryResult(List.of(), List.of(), List.of(
                new SalesDailyRowsQueryResult.PaymentMethod(WEEK_START, "KRW", "CARD", Long.MAX_VALUE - 1, Long.MAX_VALUE - 1),
                new SalesDailyRowsQueryResult.PaymentMethod(WEEK_END, "KRW", "CARD", 1, 1),
                new SalesDailyRowsQueryResult.PaymentMethod(WEEK_END, "KRW", "EASY_PAY", 2, 200),
                new SalesDailyRowsQueryResult.PaymentMethod(WEEK_END, "USD", "CARD", 3, 300)), List.of());

            JsonNode currencies = generateWeek(rows, List.of()).path("currencies");

            assertThat(currencies).hasSize(2);
            JsonNode krw = currencies.get(0);
            assertThat(krw.path("currency").asString()).isEqualTo("KRW");
            assertThat(krw.path("paymentMethods")).isEqualTo(mapper.readTree("""
                [
                  {"method":"CARD","approvalCount":9223372036854775807,"grossApprovedAmount":9223372036854775807},
                  {"method":"EASY_PAY","approvalCount":2,"grossApprovedAmount":200}
                ]
                """));
            JsonNode usd = currencies.get(1);
            assertThat(usd.path("currency").asString()).isEqualTo("USD");
            assertThat(usd.path("paymentMethods")).isEqualTo(mapper.readTree("""
                [{"method":"CARD","approvalCount":3,"grossApprovedAmount":300}]
                """));
        }

        @Test
        @DisplayName("직전 같은 단위 기간 대비 증감 — 직전 값이 0 이면 증감률은 null")
        void comparisonWithPreviousPeriod() {
            JsonNode result = generateWeek(weekRows(), List.of(summary(LocalDate.of(2026, 11, 20), "KRW", "DOMESTIC", 2, 100000, 0, 0, 0)));

            JsonNode krw = result.path("currencies").get(0).path("comparison");
            assertThat(krw.path("previousOrderCount").asLong()).isEqualTo(2);
            assertThat(krw.path("orderCount").path("difference").asLong()).isEqualTo(2);
            assertThat(krw.path("orderCount").path("rate").decimalValue()).isEqualByComparingTo("1");
            assertThat(krw.path("grossAmount").path("difference").asLong()).isEqualTo(30002);
            assertThat(krw.path("grossAmount").path("rate").decimalValue()).isEqualByComparingTo("0.3");
            assertThat(krw.path("netAmount").path("rate").decimalValue()).isEqualByComparingTo("0.2");
            JsonNode usd = result.path("currencies").get(1).path("comparison");
            assertThat(usd.path("previousGrossAmount").asLong()).isZero();
            assertThat(usd.path("grossAmount").path("difference").asLong()).isEqualTo(10000);
            assertThat(usd.path("grossAmount").path("rate").isNull()).isTrue();
            assertThat(result.path("previousMissingDateCount").asInt()).isEqualTo(6);
        }

        @Test
        @DisplayName("상위 상품 10개(줄 금액 순, 같으면 수량 많은 순) · 기간 중 바뀐 이름은 최신 · 카테고리는 최상위별 합과 미분류 한 줄")
        void topProductsAndCategories() {
            JsonNode krw = generateWeek(weekRows(), List.of()).path("currencies").get(0);

            JsonNode top = krw.path("topProducts");
            assertThat(top).hasSize(10);
            List<String> ids = new ArrayList<>();
            top.forEach(item -> ids.add(item.path("productId").asString()));
            assertThat(ids).containsExactly("2", "1", "3", "4", "5", "6", "7", "8", "9", "10");
            assertThat(top.get(0).path("rank").asInt()).isEqualTo(1);
            assertThat(top.get(1).path("productName").asString()).isEqualTo("새 이름");
            assertThat(top.get(1).path("quantity").asLong()).isEqualTo(3);
            assertThat(top.get(1).path("lineAmount").asLong()).isEqualTo(11000);

            JsonNode categories = krw.path("categories");
            assertThat(categories).hasSize(3);
            assertThat(categories.get(0).path("rootCategoryId").asString()).isEqualTo("1001");
            assertThat(categories.get(0).path("rootCategoryName").asString()).isEqualTo("상의");
            assertThat(categories.get(0).path("lineAmount").asLong()).as("12000 + 11000 + 9000 ~ 2000").isEqualTo(67000);
            assertThat(categories.get(1).path("rootCategoryId").asString()).isEqualTo("1002");
            assertThat(categories.get(1).path("lineAmount").asLong()).isEqualTo(11000);
            assertThat(categories.get(2).path("classified").asBoolean()).isFalse();
            assertThat(categories.get(2).path("rootCategoryId").isNull()).isTrue();
            assertThat(categories.get(2).path("lineAmount").asLong()).isEqualTo(1000);

            JsonNode usd = generateWeekAgainUsd();
            assertThat(usd.path("topProducts")).hasSize(1);
            assertThat(usd.path("categories").get(0).path("classified").asBoolean()).isFalse();
        }

        private JsonNode generateWeekAgainUsd() {
            return savedResult().path("currencies").get(1);
        }

        @Test
        @DisplayName("결제수단은 통화별 승인 건수 · 승인 원금 합이고, 기록 없는 날짜 · 잘린 날짜 · 안내 문구가 붙는다 — 주문 · 고객 정보는 없다")
        void paymentMethodsDatesAndNotices() {
            JsonNode result = generateWeek(weekRows(), List.of());

            JsonNode methods = result.path("currencies").get(0).path("paymentMethods");
            assertThat(methods).hasSize(2);
            assertThat(methods.get(0).path("method").asString()).isEqualTo("CARD");
            assertThat(methods.get(0).path("approvalCount").asLong()).isEqualTo(3);
            assertThat(methods.get(0).path("grossApprovedAmount").asLong()).isEqualTo(130002);
            assertThat(methods.get(1).path("method").asString()).isEqualTo("KAKAOPAY");
            assertThat(result.path("currencies").get(1).path("paymentMethods").get(0).path("method").asString()).isEqualTo("PAYPAL");

            List<String> missing = new ArrayList<>();
            result.path("missingDates").forEach(day -> missing.add(day.asString()));
            assertThat(missing).as("요약 · 결제수단 행이 모두 없는 날").containsExactly("2026-11-27", "2026-11-28", "2026-11-29");
            assertThat(result.path("truncatedDates").get(0).asString()).isEqualTo("2026-11-24");
            assertThat(result.path("periodType").asString()).isEqualTo("WEEKLY");
            assertThat(result.path("previousStartDate").asString()).isEqualTo("2026-11-16");
            assertThat(result.path("zone").asString()).isEqualTo("Asia/Seoul");
            assertThat(result.path("sourceDefinitionVersions").get(0).asString()).isEqualTo("v1");

            List<String> notices = new ArrayList<>();
            result.path("notices").forEach(line -> notices.add(line.asString()));
            assertThat(notices).contains("결제한 날 기준으로 세며 이후 취소 · 반품으로 수치가 바뀔 수 있습니다.", "30일이 지난 뒤의 취소 · 반품은 반영되지 않습니다.",
                "상품명은 집계할 때의 이름입니다.", "카테고리는 지금 기준입니다.");
            assertThat(notices).anyMatch(line -> line.contains("매출 기록이 없는 날짜")).anyMatch(line -> line.contains("합계가 전체가 아닙니다"));
            String json = savedReport().resultJson();
            assertThat(json).doesNotContain("orderId", "orderNumber", "memberId", "customer");
        }

        @Test
        @DisplayName("이번 기간 주문이 없고 직전에만 있으면 객단가 · 비율은 null, 증감률은 -100% 다. 아무 행도 없으면 모든 날짜가 기록 없음이다")
        void emptyCurrentPeriod() {
            JsonNode result = generateWeek(empty(), List.of(summary(LocalDate.of(2026, 11, 20), "USD", "INTERNATIONAL", 2, 5000, 0, 0, 0)));

            JsonNode usd = result.path("currencies").get(0);
            assertThat(usd.path("totals").path("orderCount").asLong()).isZero();
            assertThat(usd.path("totals").path("averageOrderAmount").isNull()).isTrue();
            assertThat(usd.path("totals").path("cancellationRate").isNull()).isTrue();
            assertThat(usd.path("comparison").path("grossAmount").path("rate").decimalValue()).isEqualByComparingTo("-1");
            assertThat(usd.path("dailyNetSales").isArray()).isTrue();
            assertThat(usd.path("dailyNetSales")).isEmpty();
            assertThat(result.path("missingDates")).hasSize(7);
            assertThat(result.path("truncatedDates")).isEmpty();
        }
    }
}
