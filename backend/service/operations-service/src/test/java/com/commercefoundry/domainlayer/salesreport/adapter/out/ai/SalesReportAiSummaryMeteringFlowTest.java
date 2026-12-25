package com.commercefoundry.domainlayer.salesreport.adapter.out.ai;

import static com.commercefoundry.ai.support.StubMessagesServer.error;
import static com.commercefoundry.ai.support.StubMessagesServer.ok;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiRequest;
import com.commercefoundry.ai.prompt.PromptTemplates;
import com.commercefoundry.ai.support.StubMessagesServer;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.salesreport.adapter.in.event.SalesReportAiSummaryEventListener;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportContent;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryCandidate;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportZeroSales;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.service.SalesReportAiSummaryInputFacade;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportAiSummaryJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportSummaryProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.JobProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** 실제 ai-core 클라이언트를 루프백 제공자에 연결해 공통 원장의 정산을 검증한다. */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:sales-report-ai-metering;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "operations.jobs.worker.enabled=false",
    "ai.enabled=true",
    "ai.provider=anthropic",
    "ai.api-key=test-only-key",
    "ai.allow-insecure-loopback=true",
    "ai.default-model=test-small",
    "ai.features.sales-report-summary.model=test-small",
    "ai.features.sales-report-summary.max-tokens=128",
    "ai.connect-timeout=2s",
    "ai.read-timeout=4s",
    "ai.request-timeout=5s",
    "ai.max-retries=0"
})
@ActiveProfiles("test")
class SalesReportAiSummaryMeteringFlowTest {

    private static final Instant NOW = Instant.parse("2026-11-28T22:30:00Z");
    private static final String PRODUCT_NAME = "ZZTOP 비밀상품 é";
    private static final long PRODUCT_ID = 7_770_001_234L;
    private static final Pattern UNICODE_ESCAPE = Pattern.compile("\\\\+u([0-9a-fA-F]{4})");
    private static final StubMessagesServer SERVER = new StubMessagesServer();
    private static final List<SalesReportSummaryCandidate> FACTS = List.of(
        new SalesReportSummaryCandidate("KRW_ORDER_COUNT", "저장 집계 기준 KRW 주문 수는 3건입니다."),
        new SalesReportSummaryCandidate("KRW_NET_AMOUNT", "저장 집계 기준 순매출은 90,000원입니다."),
        new SalesReportSummaryCandidate("USD_NET_AMOUNT", "저장 집계 기준 순매출은 USD 12.34입니다.")
    );

    @Autowired
    private SalesReportAiSummaryAdapter adapter;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SalesReportSummaryProcessor summaries;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private SalesReportAiSummaryInputFacade input;

    @Autowired
    private SalesReportStoreProcessor store;

    @Autowired
    private JobRepositoryPort jobs;

    @Autowired
    private JobProperties jobProperties;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private PromptTemplates templates;

    @Autowired
    private ObjectMapper mapper;

    @DynamicPropertySource
    static void configureProvider(DynamicPropertyRegistry registry) {
        registry.add("ai.base-url", SERVER::baseUrl);
    }

    @AfterAll
    static void stopProvider() {
        SERVER.close();
    }

    @Test
    void reportFlagDefaultsToOffWithGlobalAiEnabled() {
        assertThat(summaries.enabled()).isFalse();
        assertThat(context.getBeansOfType(SalesReportAiSummaryEventListener.class)).isEmpty();
    }

    @Test
    @DisplayName("요약 기능의 구조화 호출은 허용 사실만 전송하고 자식 작업으로 원장에 정산한다")
    void validSelectionIsMeteredByChildJob() {
        long jobId = 72001L;
        int requestsBefore = SERVER.received().size();
        SERVER.reply(ok("""
            {"factIds":["USD_NET_AMOUNT","KRW_ORDER_COUNT","KRW_NET_AMOUNT"]}
            """, "end_turn"));

        assertThat(adapter.select(FACTS, jobId)).containsExactly("USD_NET_AMOUNT", "KRW_ORDER_COUNT", "KRW_NET_AMOUNT");
        assertThat(SERVER.received()).hasSize(requestsBefore + 1);
        assertThat(SERVER.received().getLast().body())
            .contains("USD_NET_AMOUNT", "KRW_ORDER_COUNT", "KRW_NET_AMOUNT")
            .doesNotContain("job:" + jobId, String.valueOf(jobId), "productId", "customerName", "reportId");

        Map<String, Object> row = ledgerRow(jobId);
        assertThat(row.get("feature")).isEqualTo("sales-report-summary");
        assertThat(row.get("provider")).isEqualTo("anthropic");
        assertThat(row.get("status")).isEqualTo("COMPLETED");
        assertThat(row.get("structured")).isEqualTo(true);
        assertThat(((Number) row.get("input_tokens")).longValue()).isEqualTo(12L);
        assertThat(((Number) row.get("output_tokens")).longValue()).isEqualTo(5L);
    }

    @Test
    @DisplayName("제공자 오류는 요약을 생략하고 예약을 FAILED로 정산한다")
    void providerFailureIsSettledAndReturnsNoSelection() {
        long jobId = 72002L;
        int requestsBefore = SERVER.received().size();
        SERVER.reply(error(500, "api_error"));

        assertThat(adapter.select(FACTS, jobId)).isEmpty();
        assertThat(SERVER.received()).hasSize(requestsBefore + 1);

        Map<String, Object> row = ledgerRow(jobId);
        assertThat(row.get("feature")).isEqualTo("sales-report-summary");
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(((Number) row.get("cost_micros")).longValue()).isZero();
    }

    @Test
    @DisplayName("상품명과 상품 ID는 렌더링한 요청과 실제 전송 본문에 없고 서버가 저장하는 문장에만 있다")
    void productNameStaysOnTheServer() {
        long jobId = 72003L;
        long parentId = 72103L;
        SalesReport report = reportWithTopProduct(72203L, parentId);
        store.save(report, true);
        transactions.executeWithoutResult(status -> jobs.insert(Job.register(parentId, SalesReportJobProcessor.TYPE, "{}", null, null, 0, NOW, 1)
            .claim("metering-test-worker", NOW, Duration.ofMinutes(1)).succeed("{\"reportId\":\"" + report.id() + "\"}", NOW)));
        var enabled = new SalesReportSummaryProcessor(mapper, true);
        JobExecution execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(jobId);
        when(execution.payloadJson()).thenReturn(enabled.jobRequest(parentId).payloadJson());
        int requestsBefore = SERVER.received().size();
        SERVER.reply(ok("""
            {"factIds":["KRW_TOP_PRODUCT","KRW_NET_AMOUNT","KRW_ORDER_COUNT"]}
            """, "end_turn"));

        String result = new SalesReportAiSummaryJobProcessor(enabled, input, adapter, jobProperties).execute(execution).resultJson();

        assertThat(SERVER.received()).hasSize(requestsBefore + 1);
        String body = SERVER.received().getLast().body();
        assertNoProduct(body);
        assertThat(enabled.readResult(parentId, report.id(), result)).get().satisfies(stored -> assertThat(stored.lines()).first()
            .isEqualTo("저장 집계 기준 KRW 상품 주문 금액(환불 차감 전) 1위는 ‘" + PRODUCT_NAME + "’(3개, 120,000원)입니다."));

        AiClient client = mock(AiClient.class);
        when(client.complete(any(AiRequest.class), eq(SalesReportAiSummaryAdapter.Selection.class), any()))
            .thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "sales-report-summary", 500, "api_error"));
        new SalesReportAiSummaryAdapter(client, templates, mapper).select(
            enabled.facts(report, SalesReportZeroSales.NONE).stream().map(SalesReportSummaryFact::candidate).toList(), jobId);
        var rendered = ArgumentCaptor.forClass(AiRequest.class);
        verify(client).complete(rendered.capture(), eq(SalesReportAiSummaryAdapter.Selection.class), any());
        assertThat(rendered.getValue().promptVersion()).isEqualTo(2);
        assertThat(rendered.getValue().sensitiveValues()).isEmpty();
        assertNoProduct(mapper.writeValueAsString(rendered.getValue()));
    }

    /** 이름이 JSON 이스케이프(겹친 이스케이프 포함)로 남아도 걸리도록 원문과 푼 본문을 함께 본다. */
    private void assertNoProduct(String json) {
        String decoded = UNICODE_ESCAPE.matcher(json).replaceAll(match -> Matcher.quoteReplacement(
            Character.toString((char) Integer.parseInt(match.group(1), 16))));
        assertThat(mapper.readTree(json).isObject()).isTrue();
        assertThat(decoded).contains("KRW_TOP_PRODUCT", "1위 상품의 이름을 알리는 문장입니다. 그 상품은 3개, 120,000원입니다.");
        for (String text : List.of(json, decoded)) {
            assertThat(text).doesNotContain(PRODUCT_NAME, "비밀상품", "ZZTOP", Long.toString(PRODUCT_ID), "productName", "productId", "topProducts");
        }
    }

    private SalesReport reportWithTopProduct(long reportId, long parentId) {
        var period = SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, LocalDate.of(2026, 11, 28));
        LocalDate date = period.startDate();
        var rows = new SalesDailyRowsQueryResult(
            List.of(new SalesDailyRowsQueryResult.Summary(date, "KRW", "DOMESTIC", 2, 200_000, 0, 200_000, 0, 0, "v1")),
            List.of(new SalesDailyRowsQueryResult.ProductTotal("KRW", PRODUCT_ID, PRODUCT_NAME, null, null, 3, 120_000, 2, date)),
            List.of(), List.of());
        var content = SalesReportContent.assemble(period, ZoneId.of("Asia/Seoul"), rows, List.of(), true);
        return new SalesReport(reportId, period, SalesReport.Source.SCHEDULED, parentId, "v2", mapper.writeValueAsString(content), NOW);
    }

    private Map<String, Object> ledgerRow(long jobId) {
        return jdbcTemplate.queryForMap("""
            select feature, provider, status, structured, input_tokens, output_tokens, cost_micros
            from operations.ai_usage_call where caller_ref = ?
            """, "job:" + jobId);
    }
}
