package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import static com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantResponsesStub.JSON;
import static com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantResponsesStub.TERRA;
import static com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantResponsesStub.success;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.adapter.in.admin.dto.item.JobAdminItem;
import com.commercefoundry.domainlayer.job.application.command.JobAdminSearchCommand;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.port.in.JobAdminUseCase;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesInquiryResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesInquirySubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesInquiryFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesDailyReportWriteProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 매출 문장 문의의 접수 → 실행 → 조회를 실제 빈 · H2 · 루프백 모델 응답으로 한 번 잇는다. 작업 신호(Kafka)와 권한 원격 조회만 대신한다.
 * 갈래별 규칙은 각 단위 시험이 본다. 상품 · 금액 · 질문은 모두 가짜다.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:operations-assistant-inquiry;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "operations.jobs.worker.enabled=false", "operations.assistant.sales-inquiry.enabled=true", "ai.enabled=true", "ai.provider=anthropic",
    "ai.api-key=stub-key", "ai.openai.api-key=stub-key", "ai.allow-insecure-loopback=true", "ai.max-retries=0"
})
@ActiveProfiles({"test", "assistant-openai"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AssistantSalesInquiryFlowH2Test {

    private static final Instant NOW = Instant.parse("2026-12-15T00:00:00Z");
    private static final MemberPrincipal REQUESTER = new MemberPrincipal(71L, MemberRole.MANAGER, "synthetic-token-id", NOW);
    private static final String QUESTION = "카테고리별로 3개만, 지난주에 뭐가 많이 팔렸어?";
    private static final AssistantResponsesStub STUB = new AssistantResponsesStub();

    @Autowired private AssistantSalesInquiryFacade inquiries;
    @Autowired private AssistantSalesInquiryJobProcessor handler;
    @Autowired private JobClaimProcessor claims;
    @Autowired private JobRunProcessor runs;
    @Autowired private SalesDailyReportWriteProcessor sales;
    @Autowired private JobAdminUseCase jobs;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private AssistantSalesQuestionExecutionAccessPort access;

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClock {

        @Bean
        @Primary
        Clock inquiryTestClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry registry) {
        registry.add("ai.openai.base-url", STUB::baseUrl);
        registry.add("ai.openai.model", () -> TERRA);
    }

    @AfterAll
    static void stop() {
        STUB.close();
    }

    @Test
    @DisplayName("문장을 접수하고 실행하면 저장된 일별 매출로 만든 답이 조회되고, 모델에는 날짜와 문장만 간다")
    void answersAQuestionFromStoredDailySales() {
        when(access.checkReportRead(71L)).thenReturn(AssistantSalesQuestionExecutionAccess.GRANTED);
        // 지난주 = 2026-12-07(월) ~ 12-13(일). 12-10 은 기록이 없고 12-14 는 범위 밖이다
        for (int day : new int[] {7, 8, 9, 11, 12, 13, 14}) {
            sales.replace(daily(LocalDate.of(2026, 12, day), day == 14 ? 100 : 1));
        }
        STUB.reply(success(TERRA, "{\"tool\":\"TOP_PRODUCTS\",\"unsupportedReason\":\"NONE\",\"period\":\"LAST_WEEK\",\"startDate\":\"\",\"endDate\":\"\","
            + "\"currency\":\"UNSPECIFIED\"}"));

        var accepted = inquiries.submit(REQUESTER, new AssistantSalesInquirySubmitCommand("11f0a000-0000-4000-8000-000000000071", QUESTION));
        long id = Long.parseLong(accepted.inquiryId());
        assertThat(read(id).status().code()).isEqualTo("QUEUED");

        Job claimed = claims.claim(id, 0, AssistantSalesInquiryJobProcessor.JOB_TYPE, "flow-worker", Duration.ofMinutes(1)).job();
        assertThat(claimed).as("가져간 작업").isNotNull();
        assertThat(read(id).status().code()).isEqualTo("RUNNING");
        var execution = new Execution(claimed, new ArrayList<>());
        assertThat(runs.succeed(id, "flow-worker", claimed.attempt(), handler.execute(execution).resultJson())).isTrue();

        var response = read(id);
        assertThat(response.status().code()).isEqualTo("SUCCEEDED");
        var answer = response.answer();
        assertThat(answer.kind().code()).isEqualTo("TOP_PRODUCTS");
        assertThat(answer.evidence().code()).isEqualTo("PARTIAL");
        assertThat(answer.missingDates()).containsExactly(LocalDate.of(2026, 12, 10));
        assertThat(answer.currencies()).singleElement().satisfies(currency -> {
            assertThat(currency.currency()).isEqualTo("KRW");
            assertThat(currency.rows()).extracting(AssistantSalesInquiryResponse.Row::name).containsExactly("합성 저고리", "합성 치마");
            assertThat(currency.rows()).extracting(row -> row.amount().amount()).containsExactly(300_000L, 180_000L);
        });
        assertThat(answer.text()).isEqualTo("2026-12-07 ~ 2026-12-13 중 매출 기록이 있는 6일의 상품별 주문 금액입니다. "
            + "원화 1위는 ‘합성 저고리’(12개, 300,000원)입니다. 환불을 빼지 않은 주문 금액 기준입니다.");
        assertThat(answer.answeredAt()).isEqualTo(NOW);

        var input = JSON.readTree(STUB.requests.remove().at("/input/0/content/0/text").asText());
        assertThat(input).isEqualTo(JSON.createObjectNode().put("today", "2026-12-15").put("question", "카테고리별 3개만, 지난주에 뭐가 많이 팔렸어?"));
        assertThat(STUB.requests).as("모델은 한 번만 부른다").isEmpty();
        assertThat(jdbc.queryForList("select feature from operations.ai_usage_call where caller_ref = ?", String.class, "job:" + id))
            .containsExactly("assistant-sales-interpretation");
        assertThat(execution.messages()).isNotEmpty().allSatisfy(message -> assertThat(message).doesNotContain("뭐가", "팔렸"));
    }

    @Test
    @DisplayName("작업 목록 · 상세 · 취소는 요청자 본인에게만 열리고, 상세에 질문 문장이 없다")
    void showsTheJobOnlyToItsRequester() {
        var accepted = inquiries.submit(REQUESTER, new AssistantSalesInquirySubmitCommand("11f0a000-0000-4000-8000-000000000072", "합성 질문 어제 매출"));
        long id = Long.parseLong(accepted.inquiryId());
        var permissions = Set.of(AdminPermission.REPORT_READ);
        var search = new JobAdminSearchCommand(null, AssistantSalesInquiryJobProcessor.JOB_TYPE, 0, 20);

        assertThat(jobs.getJobs(search, 72L, permissions).contents()).isEmpty();
        assertThatThrownBy(() -> jobs.getJob(id, 72L, permissions)).isInstanceOf(JobException.class);
        assertThatThrownBy(() -> jobs.cancel(id, 72L)).isInstanceOf(JobException.class);

        assertThat(jobs.getJobs(search, 71L, permissions).contents()).extracting(JobAdminItem::jobId).contains(accepted.inquiryId());
        assertThat(jobs.getJob(id, 71L, permissions).toString()).doesNotContain("합성 질문");
        assertThat(jobs.cancel(id, 71L).status().code()).isEqualTo("CANCELLED");
        assertThat(read(id).status().code()).isEqualTo("CANCELLED");
    }

    private AssistantSalesInquiryResponse read(long id) {
        return inquiries.get(REQUESTER, Long.toString(id));
    }

    private static SalesDailyReport daily(LocalDate date, int multiplier) {
        long items = 80_000L * multiplier;
        return new SalesDailyReport(date, "v1", false, NOW, List.of(new SalesDailyReport.Summary("KRW", "DOMESTIC", 2, items, 0, items, 0, items, 0, 0)),
            List.of(new SalesDailyReport.Product(7301, "KRW", "합성 저고리", 2L * multiplier, 50_000L * multiplier, 2, 1011L, "저고리", 1001L, "상의"),
                new SalesDailyReport.Product(7302, "KRW", "합성 치마", multiplier, 30_000L * multiplier, 1, null, null, null, null)),
            List.of(new SalesDailyReport.PaymentMethod("KRW", "CARD", 2, items)));
    }

    private record Execution(Job job, List<String> messages) implements JobExecution {
        @Override public long jobId() { return job.id(); }
        @Override public String type() { return job.type(); }
        @Override public String workerId() { return job.workerId(); }
        @Override public int attempt() { return job.attempt(); }
        @Override public String payloadJson() { return job.payloadJson(); }
        @Override public Instant startedAt() { return job.startedAt(); }
        @Override public void checkpoint(int percent, String message) { messages.add(message); }
        @Override public boolean isCancelRequested() { return false; }
    }
}
