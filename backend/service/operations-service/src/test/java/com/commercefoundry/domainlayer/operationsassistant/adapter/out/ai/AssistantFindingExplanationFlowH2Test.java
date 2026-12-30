package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import static com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantResponsesStub.JSON;
import static com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantResponsesStub.TERRA;
import static com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantResponsesStub.success;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.fulfillmentevidence.adapter.out.client.FulfillmentEvidenceSourceAdapter;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentOrderSourcePort.OrderCandidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentOrderSourcePort.OrderCandidateQueryResult;
import com.commercefoundry.domainlayer.job.adapter.in.admin.dto.item.JobAdminItem;
import com.commercefoundry.domainlayer.job.application.command.JobAdminSearchCommand;
import com.commercefoundry.domainlayer.job.application.port.in.JobAdminUseCase;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.notification.application.port.out.OperatorNotificationRecipientQueryPort;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.item.AssistantFindingAdminItem;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantFindingExplanationResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingExplanationSubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingSearchCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.model.AssistantFindingStatusFilter;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingAdminUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingExplanationAdminUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingScanSchedulerUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingScanLockPort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.OverdueFulfillmentFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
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
 * 탐지 스캔이 저장한 결과의 설명을 접수 → 실행 → 조회까지 실제 빈 · H2 · 루프백 모델 응답으로 잇고, AI 가 실패해도 스캔과 목록이 그대로임을 본다.
 * 주문 원천 · 알림 수신자 · 스캔 락 · 권한 원격 조회와 작업 신호(Kafka)만 대신한다. 갈래별 규칙은 각 단위 시험이 본다. 주문 아이디는 모두 가짜다.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:operations-assistant-explanation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "operations.jobs.worker.enabled=false", "operations.assistant.finding-explanation.enabled=true", "operations.assistant.findings.overdue-fulfillment.enabled=true",
    // 정기 실행은 시험 중에 돌지 않게 미루고 시험이 직접 부른다
    "operations.assistant.findings.scan.enabled=true", "operations.assistant.findings.scan.initial-delay=1d",
    "ai.enabled=true", "ai.provider=anthropic", "ai.api-key=stub-key", "ai.openai.api-key=stub-key", "ai.allow-insecure-loopback=true", "ai.max-retries=0"
})
@ActiveProfiles({"test", "assistant-openai"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AssistantFindingExplanationFlowH2Test {

    private static final Instant NOW = Instant.parse("2026-12-15T00:00:00Z");
    private static final MemberPrincipal REQUESTER = new MemberPrincipal(71L, MemberRole.MANAGER, "synthetic-token-id", NOW);
    private static final String TYPE = "OVERDUE_FULFILLMENT";
    private static final long FIRST_ORDER = 9_250_000_000_000_007L;
    private static final AssistantResponsesStub STUB = new AssistantResponsesStub();

    @Autowired private AssistantFindingScanSchedulerUseCase scan;
    @Autowired private AssistantFindingAdminUseCase list;
    @Autowired private AssistantFindingExplanationAdminUseCase explanations;
    @Autowired private AssistantFindingExplanationJobProcessor handler;
    @Autowired private JobClaimProcessor claims;
    @Autowired private JobRunProcessor runs;
    @Autowired private JobAdminUseCase jobs;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MovingClock clock;
    @MockitoBean private AssistantSalesQuestionExecutionAccessPort access;
    @MockitoBean private FulfillmentEvidenceSourceAdapter orders;
    @MockitoBean private OperatorNotificationRecipientQueryPort recipients;
    @MockitoBean private AssistantFindingScanLockPort lock;

    private final Map<Long, Instant> overdueOrders = new TreeMap<>();
    private long keys = 1;

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClock {

        @Bean
        @Primary
        MovingClock explanationTestClock() {
            return new MovingClock();
        }
    }

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry registry) {
        registry.add("ai.openai.base-url", STUB::baseUrl);
        registry.add("ai.openai.model", () -> TERRA);
    }

    @BeforeEach
    void startEmpty() {
        jdbc.update("delete from operations.assistant_finding");
        jdbc.update("delete from operations.assistant_finding_scan");
        jdbc.update("delete from operations.notification");
        clock.now = NOW;
        STUB.requests.clear();
        overdueOrders.clear();
        when(access.checkReportRead(71L)).thenReturn(AssistantSalesQuestionExecutionAccess.GRANTED);
        when(recipients.findActiveOperatorIds(AdminPermission.FULFILLMENT_READ)).thenReturn(List.of(71L, 72L));
        when(orders.readCandidates(any())).thenAnswer(call -> new OrderCandidateQueryResult(overdueOrders.entrySet().stream()
            .sorted(Map.Entry.comparingByValue()).map(order -> new OrderCandidate(Long.toString(order.getKey()), order.getValue())).toList(), false, false));
        doAnswer(call -> {
            call.getArgument(1, Runnable.class).run();
            return null;
        }).when(lock).runLocked(any(), any());
    }

    @AfterAll
    static void stop() {
        STUB.close();
    }

    @Test
    @DisplayName("스캔이 저장한 결과를 접수 → 실행 → 조회로 설명하고, 모델에는 서버가 만든 문장만 간다 — 주문 · 탐지 결과 아이디는 없다")
    void explainsTheScannedFindings() {
        overdue(FIRST_ORDER, 49);
        overdue(FIRST_ORDER + 1, 50);
        overdue(FIRST_ORDER + 2, 200);
        scan.scan();
        STUB.reply(success(TERRA, "{\"tier\":\"ROUTINE\"}"));
        STUB.reply(success(TERRA, "{\"factIds\":[\"NEXT\",\"SEVERITY\"]}"));

        long id = submit();
        assertThat(read(id).status().code()).isEqualTo("QUEUED");
        var claimed = claim(id);
        assertThat(read(id).status().code()).isEqualTo("RUNNING");
        assertThat(runs.succeed(id, "flow-worker", claimed.attempt(), handler.execute(new Execution(claimed)).resultJson())).isTrue();

        var response = read(id);
        assertThat(response.status().code()).isEqualTo("SUCCEEDED");
        assertThat(response.explanation().countedAt()).isEqualTo(NOW);
        assertThat(response.explanation().openCount()).isEqualTo(3);
        assertThat(response.explanation().severityCounts()).extracting(row -> row.severity().code() + " " + row.count())
            .containsExactly("CRITICAL 0", "WARNING 3", "INFO 0");
        assertThat(response.explanation().sentences()).extracting(AssistantFindingExplanationResponse.Sentence::text).containsExactly(
            "확인이 필요한 ‘출고 지연 주문’ 탐지 결과는 3건입니다.", "결제 후 48시간이 지나도록 출고되지 않은 주문을 찾는 규칙입니다.",
            "탐지 결과 목록에서 주문을 하나씩 열어 출고가 늦어진 이유를 확인해 주세요.", "심각도는 주의 3건입니다.");

        var classification = STUB.requests.remove();
        var selection = STUB.requests.remove();
        assertThat(STUB.requests).as("모델은 두 번만 부른다").isEmpty();
        assertThat(classification.at("/input/0/content/0/text").asText()).isEqualTo("SIMPLE_SUMMARY");
        assertThat(JSON.readTree(selection.at("/input/0/content/0/text").asText())).isEqualTo(JSON.readTree("""
            {"task":"SIMPLE_SUMMARY","facts":[
            {"id":"SEVERITY","value":"심각도는 주의 3건입니다."},
            {"id":"WINDOW","value":"기준 시간을 넘긴 지 31일이 안 된 주문만 찾습니다. 더 오래된 주문은 목록에서 빠지므로 따로 확인해야 합니다."},
            {"id":"UNIT","value":"한 건은 주문 하나입니다."},
            {"id":"ALERT","value":"새로 찾은 건은 이 목록을 볼 수 있는 운영자에게 알림을 보냅니다."},
            {"id":"NEXT","value":"탐지 결과 목록에서 주문을 하나씩 열어 출고가 늦어진 이유를 확인해 주세요."}]}"""));
        var findingIds = openFindings().stream().map(AssistantFindingAdminItem::findingId).toList();
        assertThat(findingIds).hasSize(3);
        for (var request : List.of(classification, selection)) {
            assertThat(request.toString()).doesNotContain("925000000000000").doesNotContain(findingIds);
        }
        assertThat(jdbc.queryForList("select feature from operations.ai_usage_call where caller_ref = ? order by feature", String.class, "job:" + id))
            .containsExactly("assistant-classification", "assistant-routine");

        var search = new JobAdminSearchCommand(null, AssistantFindingExplanationJobProcessor.JOB_TYPE, 0, 20);
        var reportRead = Set.of(AdminPermission.REPORT_READ);
        assertThat(jobs.getJobs(search, 71L, reportRead).contents()).extracting(JobAdminItem::jobId).contains(Long.toString(id));
        assertThat(jobs.getJobs(search, 72L, reportRead).contents()).as("작업 목록은 요청자 본인에게만 보인다").isEmpty();
    }

    @Test
    @DisplayName("AI 장애와 월 한도 초과로 설명이 실패해도 목록 조회와 스캔 한 회 · 알림 저장은 그대로다")
    void keepsTheListAndTheScanWhenTheModelFails() {
        overdue(FIRST_ORDER, 49);
        scan.scan();
        var listed = openFindings();
        assertThat(listed).hasSize(1);

        STUB.reply(503, "{\"error\":{\"type\":\"synthetic_error\",\"message\":\"synthetic failure\"}}", 0);
        assertModelFailure("ASSISTANT_AI_UNAVAILABLE");
        STUB.requests.remove();
        assertThat(openFindings()).isEqualTo(listed);

        // application-test.yml 의 월 한도 10 USD 를 모두 쓴 상태
        long reservedBefore = jdbc.queryForObject("select reserved_micros from operations.ai_usage_month", Long.class);
        jdbc.update("update operations.ai_usage_month set reserved_micros = 10000000");
        try {
            assertModelFailure("ASSISTANT_AI_BUDGET_EXCEEDED");
            assertThat(STUB.requests).as("한도를 넘으면 전송하지 않는다").isEmpty();
            assertThat(openFindings()).isEqualTo(listed);

            overdue(FIRST_ORDER + 1, 60);
            clock.now = NOW.plus(Duration.ofMinutes(10));
            scan.scan();
        } finally {
            jdbc.update("update operations.ai_usage_month set reserved_micros = ?, exceeded_at = null, warned_at = null", reservedBefore);
        }

        assertThat(openFindings()).hasSize(2);
        assertThat(jdbc.queryForObject("select incomplete_reason from operations.assistant_finding_scan where type = ?", String.class, TYPE)).isNull();
        // 수신자 두 명 × 새로 찾은 스캔 두 번
        assertThat(jdbc.queryForObject("select count(*) from operations.notification where source_type = ?", Long.class,
            OverdueFulfillmentFindingProcessor.SOURCE_TYPE)).isEqualTo(4);
        assertThat(STUB.requests).as("스캔은 모델을 부르지 않는다").isEmpty();
    }

    private void assertModelFailure(String errorCode) {
        long id = submit();
        var claimed = claim(id);
        assertThatThrownBy(() -> handler.execute(new Execution(claimed)))
            .isInstanceOfSatisfying(JobExecutionException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(errorCode));
        assertThat(runs.fail(id, "flow-worker", claimed.attempt(), errorCode, null, false)).isTrue();
        var response = read(id);
        assertThat(response.status().code()).isEqualTo("FAILED");
        assertThat(response.failureNotice()).isEqualTo(handler.failureNotice(errorCode));
        assertThat(response.explanation()).isNull();
    }

    private void overdue(long orderId, long hoursAgo) {
        overdueOrders.put(orderId, NOW.minus(Duration.ofHours(hoursAgo)));
    }

    private List<AssistantFindingAdminItem> openFindings() {
        return list.getFindings(new AssistantFindingSearchCommand(AssistantFindingStatusFilter.OPEN, TYPE, 0, 20), AdminPermission.grantedTo(MemberRole.MANAGER))
            .contents();
    }

    private long submit() {
        var accepted = explanations.submit(REQUESTER, new AssistantFindingExplanationSubmitCommand(new UUID(0L, 7100L + keys++).toString(), TYPE));
        assertThat(accepted.replayed()).isFalse();
        return Long.parseLong(accepted.explanationId());
    }

    private Job claim(long id) {
        var claimed = claims.claim(id, 0, AssistantFindingExplanationJobProcessor.JOB_TYPE, "flow-worker", Duration.ofMinutes(1)).job();
        assertThat(claimed).as("가져간 작업").isNotNull();
        return claimed;
    }

    private AssistantFindingExplanationResponse read(long id) {
        return explanations.get(REQUESTER, Long.toString(id));
    }

    private record Execution(Job job, List<String> messages) implements JobExecution {
        private Execution(Job job) {
            this(job, new ArrayList<>());
        }

        @Override public long jobId() { return job.id(); }
        @Override public String type() { return job.type(); }
        @Override public String workerId() { return job.workerId(); }
        @Override public int attempt() { return job.attempt(); }
        @Override public String payloadJson() { return job.payloadJson(); }
        @Override public Instant startedAt() { return job.startedAt(); }
        @Override public void checkpoint(int percent, String message) { messages.add(message); }
        @Override public boolean isCancelRequested() { return false; }
    }

    static final class MovingClock extends Clock {

        volatile Instant now = NOW;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
