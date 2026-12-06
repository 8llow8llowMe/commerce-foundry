package com.commercefoundry.domainlayer.reorderexplanation;

import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.REORDER_EXPLANATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiStructuredResult;
import com.commercefoundry.ai.client.AiUsage;
import com.commercefoundry.domainlayer.job.adapter.in.event.JobRunEventListener;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobRepository;
import com.commercefoundry.domainlayer.job.application.port.in.JobWorkerUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.feign.ReorderExplanationSnapshotClient;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationExecutionPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationRegistrationPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.global.messaging.OutboxEntity;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import feign.Request;
import feign.Response;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 등록과 워커에 같은 영수증을 전달한다. 브로커 대신 저장된 봉투를 리스너에 직접 준다. */
@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "commerce.messaging.enabled=false",
    "operations.jobs.worker.enabled=true",
    "operations.reorder-explanation.enabled=true",
    "ai.enabled=true",
    "ai.provider=anthropic",
    "ai.api-key=synthetic-unused",
    "ai.openai.api-key=synthetic-unused",
    "ai.openai.model=test-small",
    "ai.features.reorder-explanation.provider=openai",
    "operations.ai.pricing.providers.openai.models.test-small.input=2",
    "operations.ai.pricing.providers.openai.models.test-small.output=10",
    "operations.ai.pricing.providers.openai.models.test-small.cache-write=2.5",
    "operations.ai.pricing.providers.openai.models.test-small.cache-read=0.2"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReorderExplanationRequestFlowPostgresTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String REGISTER = "/internal/v1/reorder-explanations";
    private static final String JOBS = "/api/v1/admin/jobs/";
    private static final String NOTIFICATIONS = "/api/v1/admin/notifications";
    private static final String CALCULATED_AT = "2026-11-29T00:00:00.123456Z";
    private static final long OTHER_OWNER = 824;
    private static final String EXPLANATION = "최근 판매가 이전보다 늘었습니다.";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private MockMvcTester mvc;
    @Autowired private JobWorkerUseCase worker;
    @Autowired private EventEnvelopeCodec envelopes;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobRepository jobRows;
    @Autowired private OutboxRepository outbox;
    @Autowired private ReorderExplanationInputPort inputs;
    @Autowired private ReorderExplanationRegistrationPort receipts;
    @Autowired private ReorderExplanationExecutionPort executions;
    @MockitoBean(enforceOverride = true) private ReorderExplanationSnapshotClient snapshots;
    @MockitoBean(enforceOverride = true) private AiClient ai;

    @Test
    void acceptedReceiptJoinsTheQueueResultAndOwnersCompletionNotification() throws Exception {
        long owner = 821;
        var key = key(9_007_199_254_740_993L);
        stubCurrentSnapshot(key);
        when(ai.completeSingleDispatch(any(), any(), any(), any())).thenAnswer(call -> {
            Class<?> outputType = call.getArgument(1);
            var output = JSON.readValue("{\"explanation\":\"" + EXPLANATION + "\"}", outputType);
            return new AiStructuredResult<>(output, "test-small", AiUsage.ZERO, "completed", "synthetic-response");
        });

        String jobId = accept(key, owner);
        assertThat(accept(key, owner)).isEqualTo(jobId);
        assertJob(owner, jobId, "QUEUED");
        assertThat(asAdmin(JOBS + jobId, OTHER_OWNER)).hasStatus(404)
            .bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("JOB_001");
        assertNotificationCount(owner, 0);
        verifyNoInteractions(ai);
        verify(snapshots).get(key.skuId(), CALCULATED_AT);
        assertThat(receipts.find(key)).hasValueSatisfying(receipt -> {
            assertThat(receipt.jobId()).isEqualTo(Long.parseLong(jobId));
            assertThat(receipt.requestedByMemberId()).isEqualTo(owner);
        });

        String signal = dispatchSignal(jobId);
        deliver(signal);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertNotification(owner, jobId, "JOB_SUCCEEDED"));
        assertJob(owner, jobId, "SUCCEEDED");
        assertThat(jobs.findSucceededResultJson(Long.parseLong(jobId), REORDER_EXPLANATION)).hasValueSatisfying(json -> {
            JsonNode result = JSON.readTree(json);
            assertThat(result.size()).isEqualTo(2);
            assertThat(result.path("explanation").stringValue()).startsWith(EXPLANATION);
            assertThat(executions.find(key)).hasValueSatisfying(execution -> {
                assertThat(execution.jobId()).isEqualTo(Long.parseLong(jobId));
                assertThat(execution.result().explanation()).isEqualTo(result.path("explanation").stringValue());
                assertThat(execution.result().generatedAt()).isEqualTo(Instant.parse(result.path("generatedAt").stringValue()));
            });
        });

        deliver(signal);
        assertThat(accept(key, owner)).isEqualTo(jobId);
        assertThat(register(key, OTHER_OWNER)).hasStatus(409).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(asAdmin(JOBS + jobId, OTHER_OWNER)).hasStatus(404);
        assertNotificationCount(OTHER_OWNER, 0);
        assertNotification(owner, jobId, "JOB_SUCCEEDED");
        assertThat(dispatchSignal(jobId)).isEqualTo(signal);
        verify(ai).completeSingleDispatch(any(), any(), any(), any());
        verifyNoMoreInteractions(ai);
    }

    @Test
    void acceptedBudgetFailureKeepsItsReceiptAndNotifiesTheOwnerWithoutRetry() throws Exception {
        long owner = 822;
        var key = key(32);
        stubCurrentSnapshot(key);
        when(ai.completeSingleDispatch(any(), any(), any(), any()))
            .thenThrow(new AiException(AiException.Reason.BUDGET_EXCEEDED, "reorder-explanation", null, "synthetic-debug-detail"));

        String jobId = accept(key, owner);
        String signal = dispatchSignal(jobId);
        deliver(signal);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertNotification(owner, jobId, "JOB_FAILED"));
        assertJob(owner, jobId, "FAILED");
        assertThat(asAdmin(JOBS + jobId, owner)).bodyJson().extractingPath("$.dataBody.notice")
            .isEqualTo("AI 사용량 한도에 도달해 재주문 설명을 만들지 못했습니다.");
        assertThat(jobs.findById(Long.parseLong(jobId))).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.FAILED);
            assertThat(job.attempt()).isEqualTo(1);
            assertThat(job.errorCode()).isEqualTo("REORDER_EXPLANATION_BUDGET_EXCEEDED");
            assertThat(job.resultJson()).isNull();
        });
        assertThat(executions.find(key)).hasValueSatisfying(reservation -> assertThat(reservation.result()).isNull());
        deliver(signal);
        assertThat(accept(key, owner)).isEqualTo(jobId);
        assertNotification(owner, jobId, "JOB_FAILED");
        assertThat(dispatchSignal(jobId)).isEqualTo(signal);
        verify(ai).completeSingleDispatch(any(), any(), any(), any());
        verifyNoMoreInteractions(ai);
    }

    @Test
    void staleRecommendationRejectsRegistrationWithoutAnOutboxSignalOrNotification() {
        long owner = 823;
        var key = key(33);
        long priorSignals = outbox.count();
        long priorJobs = jobRows.count();
        when(snapshots.get(key.skuId(), CALCULATED_AT)).thenAnswer(call -> snapshotResponse(409, """
            {"dataHeader":{"success":false,"resultCode":"STOCK_REORDER_005"},"dataBody":null}
            """));

        var response = register(key, owner);
        assertThat(response).hasStatus(409).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(response).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("REORDER_EXPLANATION_021");
        assertThat(response).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(receipts.find(key)).isEmpty();
        assertThat(executions.find(key)).isEmpty();
        assertThat(inputs.find(key)).isEmpty();
        assertThat(jobRows.count()).isEqualTo(priorJobs);
        assertThat(outbox.count()).isEqualTo(priorSignals);
        assertNotificationCount(owner, 0);
        verifyNoInteractions(ai);
    }

    private static Key key(long skuId) {
        return new Key(skuId, Instant.parse(CALCULATED_AT), "v1");
    }

    private void stubCurrentSnapshot(Key key) {
        when(snapshots.get(key.skuId(), CALCULATED_AT)).thenAnswer(call -> snapshotResponse(200, """
            {"dataHeader":{"success":true},"dataBody":{"skuId":"%d","calculatedAt":"%s","productName":"합성 상품",
             "salesWindowDays":28,"effectiveDays":21,"netSoldQuantity":10,"recentSoldQuantity":6,"previousSoldQuantity":3,
             "availableQuantity":4,"leadTimeDays":null,"incomingQuantity":2,"uncertainties":["SHORT_HISTORY"],
             "recommendedQuantity":25,"daysOfCover":3}}
            """.formatted(key.skuId(), CALCULATED_AT)));
    }

    private static Response snapshotResponse(int status, String body) {
        var request = Request.create(Request.HttpMethod.GET, "http://product-service/synthetic-snapshot", Map.of(), null, StandardCharsets.UTF_8, null);
        return Response.builder().request(request).status(status).body(body, StandardCharsets.UTF_8).build();
    }

    private MvcTestResult register(Key key, long owner) {
        return mvc.post().uri(REGISTER)
            .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("product-service", "operations-service"))
            .contentType(MediaType.APPLICATION_JSON).content("""
                {"skuId":%d,"calculatedAt":"%s","requestedByMemberId":%d}
                """.formatted(key.skuId(), key.calculatedAt(), owner)).exchange();
    }

    private String accept(Key key, long owner) throws Exception {
        var response = register(key, owner);
        assertThat(response).hasStatus(202).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        JsonNode body = JSON.readTree(response.getResponse().getContentAsString()).path("dataBody");
        assertThat(body.size()).isEqualTo(1);
        assertThat(body.path("jobId").isString()).isTrue();
        String jobId = body.path("jobId").stringValue();
        assertThat(jobId).matches("[1-9][0-9]+");
        return jobId;
    }

    private String dispatchSignal(String jobId) {
        var entries = outbox.findAll().stream()
            .filter(entry -> JobRunMessage.EVENT_TYPE.equals(entry.getEventType()) && jobId.equals(entry.getAggregateId()))
            .toList();
        assertThat(entries).hasSize(1);
        OutboxEntity entry = entries.getFirst();
        var envelope = envelopes.decode(entry.getPayload());
        assertThat(envelopes.payload(envelope, JobRunMessage.class)).satisfies(signal -> {
            assertThat(signal.jobId()).isEqualTo(jobId);
            assertThat(signal.type()).isEqualTo(REORDER_EXPLANATION);
            assertThat(signal.attempt()).isZero();
        });
        return entry.getPayload();
    }

    private void deliver(String signal) {
        var ack = mock(Acknowledgment.class);
        new JobRunEventListener(worker, envelopes).onJobRun(signal, ack);
        verify(ack).acknowledge();
        verifyNoMoreInteractions(ack);
    }

    private MvcTestResult asAdmin(String path, long memberId) {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(memberId, MemberRole.ADMIN).tokenValue();
        return mvc.get().uri(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    private void assertJob(long owner, String jobId, String status) {
        var response = asAdmin(JOBS + jobId, owner);
        assertThat(response).hasStatus(200).bodyJson().extractingPath("$.dataBody.jobId").isEqualTo(jobId);
        assertThat(response).bodyJson().extractingPath("$.dataBody.type").isEqualTo(REORDER_EXPLANATION);
        assertThat(response).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo(status);
    }

    private void assertNotificationCount(long owner, int expected) {
        assertThat(asAdmin(NOTIFICATIONS, owner)).hasStatus(200)
            .bodyJson().extractingPath("$.dataBody.totalElements").isEqualTo(expected);
    }

    private void assertNotification(long owner, String jobId, String kind) {
        var response = asAdmin(NOTIFICATIONS, owner);
        assertThat(response).hasStatus(200).bodyJson().extractingPath("$.dataBody.totalElements").isEqualTo(1);
        assertThat(response).bodyJson().extractingPath("$.dataBody.contents[0].kind.code").isEqualTo(kind);
        assertThat(response).bodyJson().extractingPath("$.dataBody.contents[0].linkPath").isEqualTo("/admin/jobs/" + jobId);
    }
}
