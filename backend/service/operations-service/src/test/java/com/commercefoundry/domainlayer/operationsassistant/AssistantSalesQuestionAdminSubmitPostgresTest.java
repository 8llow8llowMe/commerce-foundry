package com.commercefoundry.domainlayer.operationsassistant;

import static com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.JOB_TYPE;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesQuestionJobProcessor;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 배포 구성(처리기 빈 등록)에서 공개 질문 접수 POST 가 실제 Job · outbox 를 쓰고, 같은 키 재요청 · 다른 입력 충돌 · 권한 거부가 행을 더 만들지 않으며,
 * Location 으로 같은 질문을 읽는지 본다 (#224). 워커는 꺼 두어 질문은 실행되지 않는다. 테스트 값은 모두 가짜다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '500ms'",
    "operations.jobs.lease-sweep.initial-delay=1h",
    "operations.jobs.worker.enabled=false",
    "operations.assistant.question-submission-enabled=true"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
class AssistantSalesQuestionAdminSubmitPostgresTest {

    private static final String COLLECTION_PATH = "/api/v1/admin/assistant/questions";
    private static final long MEMBER = 71L;
    private static final long OTHER = 99L;
    private static final String KEY = "11f0a000-0000-4000-8000-0000000000b1";
    private static final String BODY = """
        {"periodType":"DAILY","date":"2020-01-12","currency":"KRW","sourceSalesReportJobId":"9007199254740994"}
        """;

    @Container
    @ServiceConnection
    private static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @LocalServerPort private int port;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JobHandlerProcessor handlers;

    @Test
    void acceptsReplaysAndReadsBackTheQuestionWithoutExtraRows() throws Exception {
        // 합성 구성 없이 배포 구성의 처리기 빈이 이 종류를 맡는다
        assertThat(handlers.find(JOB_TYPE)).hasValueSatisfying(registered ->
            assertThat(registered.handler()).isInstanceOf(AssistantSalesQuestionJobProcessor.class));
        long jobCount = count("operations.job");
        long outboxCount = count("operations.outbox");

        var accepted = post(MemberRole.MANAGER, MEMBER, KEY, BODY);
        assertThat(accepted.statusCode()).isEqualTo(202);
        assertThat(accepted.headers().firstValue("Cache-Control").orElseThrow()).contains("no-store");
        JsonNode data = mapper.readTree(accepted.body()).get("dataBody");
        assertThat(data.get("questionId").isString()).isTrue();
        String questionId = data.get("questionId").asString();
        assertThat(data.get("replayed").asBoolean()).isFalse();
        assertThat(data.get("startDate").asString()).isEqualTo("2020-01-12");
        assertThat(accepted.headers().firstValue("Location")).contains(COLLECTION_PATH + "/" + questionId);
        assertThat(accepted.body()).doesNotContain(JOB_TYPE, KEY);
        assertThat(count("operations.job")).isEqualTo(jobCount + 1);
        assertThat(count("operations.outbox")).isEqualTo(outboxCount + 1);
        Map<String, Object> row = jdbc.queryForMap("select type, status, requested_by_member_id from operations.job where id = ?", Long.parseLong(questionId));
        assertThat(row).containsEntry("type", JOB_TYPE).containsEntry("status", "QUEUED").containsEntry("requested_by_member_id", MEMBER);
        assertThat(jdbc.queryForObject("select max_attempts from operations.job where id = ?", Integer.class, Long.parseLong(questionId))).isEqualTo(2);

        var replayed = post(MemberRole.MANAGER, MEMBER, KEY.toUpperCase(), BODY);
        assertThat(replayed.statusCode()).isEqualTo(202);
        assertThat(mapper.readTree(replayed.body()).at("/dataBody/questionId").asString()).isEqualTo(questionId);
        assertThat(mapper.readTree(replayed.body()).at("/dataBody/replayed").asBoolean()).isTrue();

        var conflict = post(MemberRole.MANAGER, MEMBER, KEY, BODY.replace("2020-01-12", "2020-01-11"));
        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(mapper.readTree(conflict.body()).at("/dataHeader/resultCode").asString()).isEqualTo("OPERATIONS_ASSISTANT_002");
        assertThat(conflict.body()).doesNotContain(questionId);

        var forbidden = post(MemberRole.STAFF, MEMBER, KEY, BODY);
        assertThat(forbidden.statusCode()).isEqualTo(403);
        assertThat(mapper.readTree(forbidden.body()).at("/dataHeader/resultCode").asString()).isEqualTo("SECURITY_005");

        assertThat(count("operations.job")).isEqualTo(jobCount + 1);
        assertThat(count("operations.outbox")).isEqualTo(outboxCount + 1);

        // 활성 키는 요청자별이다 — 다른 운영자가 같은 키 · 같은 본문을 보내면 별도 질문이다
        var otherOperator = post(MemberRole.OWNER, OTHER, KEY, BODY);
        assertThat(otherOperator.statusCode()).isEqualTo(202);
        JsonNode otherData = mapper.readTree(otherOperator.body()).get("dataBody");
        assertThat(otherData.get("replayed").asBoolean()).isFalse();
        assertThat(otherData.get("questionId").asString()).isNotEqualTo(questionId);
        assertThat(count("operations.job")).isEqualTo(jobCount + 2);
        assertThat(count("operations.outbox")).isEqualTo(outboxCount + 2);
        assertThat(jdbc.queryForObject("select requested_by_member_id from operations.job where id = ?", Long.class,
            Long.parseLong(otherData.get("questionId").asString()))).isEqualTo(OTHER);

        var read = get(questionId, MemberRole.MANAGER, MEMBER);
        assertThat(read.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(read.body()).at("/dataBody/questionId").asString()).isEqualTo(questionId);
        assertThat(mapper.readTree(read.body()).at("/dataBody/status/code").asString()).isEqualTo("QUEUED");
        var foreign = get(questionId, MemberRole.OWNER, OTHER);
        assertThat(foreign.statusCode()).isEqualTo(404);
        assertThat(mapper.readTree(foreign.body()).at("/dataHeader/resultCode").asString()).isEqualTo("OPERATIONS_ASSISTANT_001");
    }

    private long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }

    private HttpResponse<String> post(MemberRole role, long memberId, String key, String body) throws Exception {
        var token = TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + COLLECTION_PATH))
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer " + token.tokenValue())
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", key)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private HttpResponse<String> get(String id, MemberRole role, long memberId) throws Exception {
        var token = TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + COLLECTION_PATH + "/" + id))
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer " + token.tokenValue())
            .GET()
            .build();
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
