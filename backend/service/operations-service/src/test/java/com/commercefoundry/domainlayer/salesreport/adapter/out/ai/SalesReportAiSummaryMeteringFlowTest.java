package com.commercefoundry.domainlayer.salesreport.adapter.out.ai;

import static com.commercefoundry.ai.support.StubMessagesServer.error;
import static com.commercefoundry.ai.support.StubMessagesServer.ok;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.ai.support.StubMessagesServer;
import com.commercefoundry.domainlayer.salesreport.adapter.in.event.SalesReportAiSummaryEventListener;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportSummaryProcessor;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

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

    private static final StubMessagesServer SERVER = new StubMessagesServer();
    private static final List<SalesReportSummaryFact> FACTS = List.of(
        new SalesReportSummaryFact("KRW_ORDER_COUNT", "저장 집계 기준 KRW 주문 수는 3건입니다."),
        new SalesReportSummaryFact("KRW_NET_AMOUNT", "저장 집계 기준 순매출은 90,000원입니다."),
        new SalesReportSummaryFact("USD_NET_AMOUNT", "저장 집계 기준 순매출은 USD 12.34입니다.")
    );

    @Autowired
    private SalesReportAiSummaryAdapter adapter;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SalesReportSummaryProcessor summaries;

    @Autowired
    private ApplicationContext context;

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

    private Map<String, Object> ledgerRow(long jobId) {
        return jdbcTemplate.queryForMap("""
            select feature, provider, status, structured, input_tokens, output_tokens, cost_micros
            from operations.ai_usage_call where caller_ref = ?
            """, "job:" + jobId);
    }
}
