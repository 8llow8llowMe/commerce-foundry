package com.commercefoundry.domainlayer.reorderexplanation;

import static com.commercefoundry.domainlayer.job.application.info.JobDispatchResult.SKIPPED;
import static com.commercefoundry.domainlayer.job.application.info.JobDispatchResult.STARTED;
import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.REORDER_EXPLANATION;
import static com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationRegistrationCommand.CURRENT_RECIPE_VERSION;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.OperationsServiceApplication;
import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiStructuredResult;
import com.commercefoundry.ai.client.AiUsage;
import com.commercefoundry.domainlayer.job.application.info.JobDispatchResult;
import com.commercefoundry.domainlayer.job.application.port.in.JobWorkerUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor.ClaimResult.Outcome;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationExecutionPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationRegistrationPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.ReorderExplanationExecutionFacade;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.ReorderExplanationExecutionFacade.Acquired;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestKeys;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Testcontainers
@EnabledWithDockerOrOnCi
class ReorderExplanationVisibilityRoundtripPostgresTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String LIST = "/api/v1/admin/stocks/reorder-suggestions";
    private static final String REGISTER = "/internal/v1/reorder-explanations";
    private static final String RESULTS = REGISTER + "/results";
    private static final String JOBS = "/api/v1/admin/jobs";
    private static final String NOTIFICATIONS = "/api/v1/admin/notifications";
    private static final String EXPLANATION = "최근 판매 추세를 확인하세요.";
    private static final long OWNER = 815_001;
    private static final long OTHER_ADMIN = 815_002;
    private static final long SKU = 9_007_199_254_740_993L;
    private static final long OTHER_SKU = SKU + 1;
    private static final Pattern TOMCAT_PORT = Pattern.compile("Tomcat started on port (\\d+)");

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @TempDir Path logs;

    @Test
    void exposesOnlyTheOwnersCurrentExplanationAndKeepsTheListThroughWorkerRecoveryAndLookupFailure() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        new ResourceDatabasePopulator(new FileSystemResource(System.getProperty("reorder.roundtrip.productDdl"))).execute(dataSource);
        var jdbc = new JdbcTemplate(dataSource);
        var generation = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MICROS);
        seedRecommendations(jdbc, generation);

        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            var proxy = new WireMockServer(wireMockConfig().bindAddress("127.0.0.1").dynamicPort());
            proxy.start();
            try (var product = startProduct(proxy.port())) {
                String productUrl = productUrl(product);
                JsonNode baseline;
                try (var operations = startOperations(productUrl, true)) {
                    connect(proxy, operations);
                    baseline = list(http, productUrl, OWNER);
                    assertThat(baseline.at("/stale").asBoolean()).isFalse();
                    assertThat(baseline.at("/suggestions/contents").size()).isEqualTo(2);
                    assertThat(item(baseline, SKU).path("recommendedQuantity").asLong()).isEqualTo(25);
                    assertThat(item(baseline, OTHER_SKU).path("recommendedQuantity").asLong()).isEqualTo(18);
                    assertThat(item(baseline, SKU).path("explanation").isNull()).isTrue();

                    String operationsUrl = operationsUrl(operations);
                    String jobId = requestExplanation(http, productUrl, SKU, generation);
                    var key = new Key(SKU, generation, CURRENT_RECIPE_VERSION);
                    assertReceipt(operations, key, jobId);
                    assertOtherAdminCannotReuseReceipt(http, productUrl, proxy, generation, jobId);
                    assertReceipt(operations, key, jobId);
                    JsonNode otherJobs = send(http, operationsUrl, OTHER_ADMIN, JOBS + "?type=" + REORDER_EXPLANATION, null, 200);
                    assertThat(otherJobs.path("totalElements").isIntegralNumber()).isTrue();
                    assertThat(otherJobs.path("totalElements").longValue()).isZero();
                    assertThat(otherJobs.path("contents")).isEqualTo(JSON.createArrayNode());
                    JsonNode saved = finishJob(operations, jobId);
                    assertJob(http, operationsUrl, jobId, "SUCCEEDED");
                    assertNotifications(http, operationsUrl, OWNER, tuple("JOB_SUCCEEDED", "/admin/jobs/" + jobId));
                    JsonNode enriched = list(http, productUrl, OWNER);
                    assertThat(saved.path("explanation").stringValue()).startsWith(EXPLANATION);
                    JsonNode expectedEnriched = baseline.deepCopy();
                    var expectedItem = (ObjectNode) item(expectedEnriched, SKU);
                    expectedItem.set("explanation", saved.path("explanation"));
                    expectedItem.set("explanationGeneratedAt", saved.path("generatedAt"));
                    assertThat(enriched).isEqualTo(expectedEnriched);
                    assertLookup(proxy, OWNER, generation, 200, 1);

                    assertThat(list(http, productUrl, OTHER_ADMIN)).isEqualTo(baseline);
                    assertLookup(proxy, OTHER_ADMIN, generation, 200, 0);

                    assertRecoveryFailure(http, productUrl, operations, generation, jobId);
                    assertThat(list(http, productUrl, OWNER)).isEqualTo(enriched);
                    assertLookup(proxy, OWNER, generation, 200, 1);

                    // 같은 SKU와 수량을 유지한 채 합성 스냅숏 세대만 전진시킨다.
                    var newer = generation.plusSeconds(1);
                    advanceGeneration(jdbc, newer);
                    var expected = (ObjectNode) baseline.deepCopy();
                    expected.put("calculatedAt", newer.toString());
                    assertThat(list(http, productUrl, OWNER)).isEqualTo(expected);
                    assertLookup(proxy, OWNER, newer, 200, 0);
                    // OFF와 503은 성공 결과가 존재하는 동일 세대에서 격리해 검증한다.
                    advanceGeneration(jdbc, generation);
                    assertThat(list(http, productUrl, OWNER)).isEqualTo(enriched);
                }
                try (var disabled = startOperations(productUrl, false)) {
                    connect(proxy, disabled);
                    assertThat(list(http, productUrl, OWNER)).isEqualTo(baseline);
                    assertLookup(proxy, OWNER, generation, 200, 0);
                }
                proxy.resetAll();
                proxy.stubFor(post(urlEqualTo(RESULTS)).willReturn(aResponse().withStatus(503)));
                assertThat(list(http, productUrl, OWNER)).isEqualTo(baseline);
                assertLookup(proxy, OWNER, generation, 503, 0);
            } finally {
                proxy.stop();
            }
        }
    }

    private static void assertLookup(WireMockServer proxy, long requester, Instant generation, int status, int items) {
        var event = proxy.getAllServeEvents().getFirst();
        assertThat(event.getRequest().getUrl()).isEqualTo(RESULTS);
        assertThat(event.getResponse().getStatus()).isEqualTo(status);
        JsonNode request = JSON.readTree(event.getRequest().getBodyAsString());
        assertThat(request.path("requestedByMemberId").longValue()).isEqualTo(requester);
        assertThat(request.path("calculatedAt").stringValue()).isEqualTo(generation.toString());
        assertThat(request.path("skuIds").values()).extracting(JsonNode::longValue).containsExactlyInAnyOrder(SKU, OTHER_SKU);
        if (status == 200) {
            JsonNode body = JSON.readTree(event.getResponse().getBodyAsString());
            assertThat(body.at("/dataHeader/success").asBoolean()).isTrue();
            assertThat(body.at("/dataBody/items").isArray()).isTrue();
            assertThat(body.at("/dataBody/items").size()).isEqualTo(items);
        }
    }

    private static ConfigurableApplicationContext startOperations(String productUrl, boolean enabled) {
        return new SpringApplicationBuilder(OperationsServiceApplication.class, StubAi.class).run(
            "--spring.profiles.active=test", "--server.port=0", "--server.address=127.0.0.1",
            "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
            "--spring.datasource.password=" + POSTGRES.getPassword(), "--spring.jpa.hibernate.ddl-auto=validate",
            "--spring.cloud.discovery.enabled=false", "--eureka.client.enabled=false", "--commerce.messaging.enabled=false",
            "--spring.cloud.openfeign.client.config.reorderExplanationSnapshotClient.url=" + productUrl,
            "--operations.jobs.worker.enabled=true", "--operations.reorder-explanation.enabled=" + enabled, "--ai.enabled=true",
            "--ai.provider=anthropic", "--ai.api-key=synthetic-unused", "--ai.openai.api-key=synthetic-unused", "--ai.openai.model=test-small",
            "--ai.allow-insecure-loopback=true", "--ai.base-url=" + productUrl, "--ai.openai.base-url=" + productUrl,
            "--ai.features.reorder-explanation.provider=openai", "--operations.ai.pricing.providers.openai.models.test-small.input=2",
            "--operations.ai.pricing.providers.openai.models.test-small.output=10",
            "--operations.ai.pricing.providers.openai.models.test-small.cache-write=2.5",
            "--operations.ai.pricing.providers.openai.models.test-small.cache-read=0.2"
        );
    }

    private static void connect(WireMockServer proxy, ConfigurableApplicationContext operations) {
        String operationsUrl = operationsUrl(operations);
        proxy.resetAll();
        proxy.stubFor(post(urlEqualTo(REGISTER)).willReturn(aResponse().proxiedFrom(operationsUrl)));
        proxy.stubFor(post(urlEqualTo(RESULTS)).willReturn(aResponse().proxiedFrom(operationsUrl)));
    }

    private static String operationsUrl(ConfigurableApplicationContext operations) {
        return loopback(((WebServerApplicationContext) operations).getWebServer().getPort());
    }

    private ProductProcess startProduct(int proxyPort) throws Exception {
        // 두 서비스의 설정·클래스패스를 분리한다. 자식에는 합성 픽스처 값만 전달한다.
        var builder = new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx384m",
            "-jar", System.getProperty("reorder.roundtrip.productJar"),
            "--server.port=0", "--server.address=127.0.0.1", "--spring.cloud.discovery.enabled=false",
            "--eureka.client.enabled=false", "--commerce.messaging.enabled=false", "--ai.enabled=false", "--storage.enabled=false",
            "--spring.jpa.hibernate.ddl-auto=validate", "--stock.reservation.expiry-sweep.initial-delay=24h",
            "--spring.cloud.openfeign.client.config.stockReorderExplanationJobClient.url=" + loopback(proxyPort),
            "--spring.cloud.openfeign.client.config.stockReorderExplanationListClient.url=" + loopback(proxyPort)
        );
        builder.directory(logs.toFile());
        var environment = builder.environment();
        environment.clear();
        environment.put("DB_URL", POSTGRES.getJdbcUrl());
        environment.put("DB_USERNAME", POSTGRES.getUsername());
        environment.put("DB_PASSWORD", POSTGRES.getPassword());
        environment.put("JWT_PUBLIC_KEY", TestKeys.publicKeyLine(TestKeys.CURRENT));
        environment.put("INTERNAL_JWT_SECRET", TestServiceTokens.secretLine(TestServiceTokens.SECRET));
        environment.put("SNOWFLAKE_DATACENTER_ID", "1");
        environment.put("SNOWFLAKE_WORKER_ID", "2");
        Path output = logs.resolve("product.log");
        return new ProductProcess(builder.redirectErrorStream(true).redirectOutput(output.toFile()).start(), output);
    }

    private static String productUrl(ProductProcess product) {
        return await().atMost(Duration.ofSeconds(90)).until(() -> {
            String log = Files.readString(product.output());
            if (!product.process().isAlive()) {
                throw new IllegalStateException("Product bootJar failed:\n" + log);
            }
            var port = TOMCAT_PORT.matcher(log);
            return port.find() ? loopback(Integer.parseInt(port.group(1))) : null;
        }, url -> url != null);
    }

    private static JsonNode finishJob(ConfigurableApplicationContext operations, String jobId) {
        StoredSignal signal = initialSignal(operations, jobId);
        assertThat(deliver(operations, signal)).isEqualTo(STARTED);
        var jobs = operations.getBean(JobRepositoryPort.class);
        String result = await().atMost(Duration.ofSeconds(20)).until(
            () -> jobs.findSucceededResultJson(Long.parseLong(jobId), REORDER_EXPLANATION).orElse(null), json -> json != null);
        return JSON.readTree(result);
    }

    private static void assertRecoveryFailure(HttpClient http, String productUrl, ConfigurableApplicationContext operations,
                                              Instant generation, String succeededId) throws Exception {
        String jobId = requestExplanation(http, productUrl, OTHER_SKU, generation);
        assertThat(jobId).isNotEqualTo(succeededId);
        var key = new Key(OTHER_SKU, generation, CURRENT_RECIPE_VERSION);
        assertReceipt(operations, key, jobId);
        long id = Long.parseLong(jobId);
        StoredSignal firstSignal = initialSignal(operations, jobId);
        var jobs = operations.getBean(JobRepositoryPort.class);

        // 첫 워커가 전송 예약을 커밋한 뒤 결과를 남기지 않고 사라진 상태를 만든다.
        String stoppedWorker = "synthetic-stopped-worker";
        var claimed = operations.getBean(JobClaimProcessor.class)
            .claim(id, firstSignal.message().attempt(), firstSignal.message().type(), stoppedWorker, Duration.ofSeconds(5));
        assertThat(claimed.outcome()).isEqualTo(Outcome.CLAIMED);
        var execution = operations.getBean(ReorderExplanationExecutionFacade.class).reserve(key, id);
        assertThat(execution).isInstanceOf(Acquired.class);
        var executions = operations.getBean(ReorderExplanationExecutionPort.class);
        var reservation = executions.find(key).orElseThrow();
        assertThat(reservation.jobId()).isEqualTo(id);
        assertThat(reservation.result()).isNull();
        Job running = jobs.findById(id).orElseThrow();
        assertThat(running.status()).isEqualTo(JobStatus.RUNNING);
        assertThat(running.attempt()).isOne();
        assertThat(running.workerId()).isEqualTo(stoppedWorker);
        assertThat(signals(operations, jobId)).containsExactly(firstSignal);
        assertThat(running.leaseExpiresAt()).isAfter(Instant.now());

        // 실제 만료 스케줄러가 같은 작업을 다시 대기열에 넣고 새 신호를 남길 때까지 기다린다.
        StoredSignal recovered = await().atMost(Duration.ofSeconds(20)).until(
            () -> signals(operations, jobId).stream().filter(signal -> signal.message().attempt() == 1).findFirst().orElse(null),
            signal -> signal != null);
        Job queued = jobs.findById(id).orElseThrow();
        assertThat(queued.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(queued.attempt()).isOne();
        assertThat(queued.errorCode()).isEqualTo(Job.LEASE_EXPIRED);
        assertSchedule(recovered, queued.scheduledAt());
        assertThat(deliver(operations, firstSignal)).isEqualTo(SKIPPED);
        assertThat(jobs.findById(id)).contains(queued);

        assertThat(deliver(operations, recovered)).isEqualTo(STARTED);
        Job failed = await().atMost(Duration.ofSeconds(20)).until(
            () -> jobs.findById(id).orElseThrow(), job -> job.status() == JobStatus.FAILED);
        assertThat(failed.attempt()).isEqualTo(2);
        assertThat(failed.errorCode()).isEqualTo("REORDER_EXPLANATION_SEND_UNKNOWN");
        assertThat(failed.resultJson()).isNull();
        assertThat(jobs.findSucceededResultJson(id, REORDER_EXPLANATION)).isEmpty();

        String operationsUrl = operationsUrl(operations);
        assertThat(assertJob(http, operationsUrl, jobId, "FAILED").path("notice").stringValue())
            .isEqualTo("설명 요청의 전송 여부를 확인할 수 없습니다.");
        assertThat(requestExplanation(http, productUrl, OTHER_SKU, generation)).isEqualTo(jobId);
        assertThat(deliver(operations, firstSignal)).isEqualTo(SKIPPED);
        assertThat(deliver(operations, recovered)).isEqualTo(SKIPPED);
        assertReceipt(operations, key, jobId);
        assertThat(jobs.findById(id)).contains(failed);
        assertThat(executions.find(key)).contains(reservation);
        assertThat(signals(operations, jobId)).containsExactlyInAnyOrder(firstSignal, recovered);

        JsonNode jobList = send(http, operationsUrl, OWNER, JOBS + "?type=" + REORDER_EXPLANATION, null, 200);
        assertThat(jobList.path("totalElements").longValue()).isEqualTo(2);
        assertThat(jobList.path("contents").values()).extracting(row -> row.path("jobId").stringValue())
            .containsExactlyInAnyOrder(succeededId, jobId);
        assertNotifications(http, operationsUrl, OWNER, tuple("JOB_SUCCEEDED", "/admin/jobs/" + succeededId), tuple("JOB_FAILED", "/admin/jobs/" + jobId));
        assertNotifications(http, operationsUrl, OTHER_ADMIN);
        var ai = operations.getBean(AiClient.class);
        verify(ai).completeSingleDispatch(any(), any(), any(), any());
        verifyNoMoreInteractions(ai);
    }

    private static void assertOtherAdminCannotReuseReceipt(HttpClient http, String productUrl, WireMockServer proxy, Instant generation, String jobId)
        throws Exception {
        var response = exchange(http, productUrl, OTHER_ADMIN, LIST + "/explanations", explanationRequest(SKU, generation), 409);
        assertThat(response.headers().firstValue("Location")).isEmpty();
        JsonNode rejected = JSON.readTree(response.body());
        assertThat(rejected.at("/dataHeader/success")).isEqualTo(JSON.getNodeFactory().booleanNode(false));
        assertThat(rejected.at("/dataHeader/resultCode").stringValue()).isEqualTo("STOCK_REORDER_006");
        assertThat(rejected.path("dataBody").isNull()).isTrue();
        assertThat(rejected.toString()).doesNotContain(jobId, Long.toString(OWNER), "REORDER_EXPLANATION_", "requestedByMemberId");

        var conflicts = proxy.getAllServeEvents().stream()
            .filter(event -> REGISTER.equals(event.getRequest().getUrl()) && event.getResponse().getStatus() == 409)
            .toList();
        assertThat(conflicts).singleElement().satisfies(event -> {
            JsonNode internalRequest = JSON.readTree(event.getRequest().getBodyAsString());
            assertThat(internalRequest.path("requestedByMemberId").longValue()).isEqualTo(OTHER_ADMIN);
            JsonNode internalFailure = JSON.readTree(event.getResponse().getBodyAsString());
            assertThat(internalFailure.at("/dataHeader/resultCode").stringValue()).isEqualTo("REORDER_EXPLANATION_022");
        });
    }

    private static String requestExplanation(HttpClient http, String productUrl, long sku, Instant generation) throws Exception {
        JsonNode accepted = send(http, productUrl, OWNER, LIST + "/explanations", explanationRequest(sku, generation), 202);
        assertThat(accepted.size()).isOne();
        assertThat(accepted.path("jobId").isString()).isTrue();
        String jobId = accepted.path("jobId").stringValue();
        assertThat(jobId).matches("[1-9][0-9]+");
        return jobId;
    }

    private static String explanationRequest(long sku, Instant generation) {
        return """
            {"skuId":"%d","calculatedAt":"%s"}
            """.formatted(sku, generation);
    }

    private static void assertReceipt(ConfigurableApplicationContext operations, Key key, String jobId) {
        assertThat(operations.getBean(ReorderExplanationRegistrationPort.class).find(key)).hasValueSatisfying(receipt -> {
            assertThat(receipt.jobId()).isEqualTo(Long.parseLong(jobId));
            assertThat(receipt.requestedByMemberId()).isEqualTo(OWNER);
        });
    }

    private static JsonNode assertJob(HttpClient http, String operationsUrl, String jobId, String status) throws Exception {
        String path = JOBS + "/" + jobId;
        JsonNode detail = send(http, operationsUrl, OWNER, path, null, 200);
        assertThat(detail.path("jobId").stringValue()).isEqualTo(jobId);
        assertThat(detail.path("type").stringValue()).isEqualTo(REORDER_EXPLANATION);
        assertThat(detail.at("/status/code").stringValue()).isEqualTo(status);
        send(http, operationsUrl, OTHER_ADMIN, path, null, 404);
        return detail;
    }

    private static void assertNotifications(HttpClient http, String operationsUrl, long owner, Tuple... expected) throws Exception {
        JsonNode inbox = send(http, operationsUrl, owner, NOTIFICATIONS, null, 200);
        assertThat(inbox.path("totalElements").longValue()).isEqualTo(expected.length);
        assertThat(inbox.path("contents").values())
            .extracting(row -> row.at("/kind/code").stringValue(), row -> row.path("linkPath").stringValue())
            .containsExactlyInAnyOrder(expected);
    }

    private static StoredSignal initialSignal(ConfigurableApplicationContext operations, String jobId) {
        var entries = signals(operations, jobId);
        assertThat(entries).hasSize(1);
        StoredSignal signal = entries.getFirst();
        assertThat(signal.message().attempt()).isZero();
        var jobs = operations.getBean(JobRepositoryPort.class);
        assertSchedule(signal, jobs.findById(Long.parseLong(jobId)).orElseThrow().scheduledAt());
        return signal;
    }

    private static List<StoredSignal> signals(ConfigurableApplicationContext operations, String jobId) {
        var codec = operations.getBean(EventEnvelopeCodec.class);
        var signals = operations.getBean(OutboxRepository.class).findAll().stream()
            .filter(row -> JobRunMessage.EVENT_TYPE.equals(row.getEventType()) && jobId.equals(row.getAggregateId()))
            .map(row -> {
                var envelope = codec.decode(row.getPayload());
                return new StoredSignal(codec.payload(envelope, JobRunMessage.class), envelope.occurredAt(), row.getAvailableAt());
            })
            .toList();
        assertThat(signals).allSatisfy(signal -> {
            assertThat(signal.message().jobId()).isEqualTo(jobId);
            assertThat(signal.message().type()).isEqualTo(REORDER_EXPLANATION);
        });
        return signals;
    }

    private static void assertSchedule(StoredSignal signal, Instant scheduledAt) {
        // PostgreSQL의 타임스탬프는 마이크로초 단위지만 JSON 봉투에는 나노초까지 남을 수 있다.
        Instant messageScheduledAt = signal.message().scheduledAt();
        assertThat(messageScheduledAt).isCloseTo(scheduledAt, within(1, ChronoUnit.MICROS));
        // 예약 시각이 이미 지났으면 EventPublisher가 봉투를 생성한 시각부터 발행할 수 있다.
        Instant expectedAvailableAt = signal.occurredAt().isAfter(messageScheduledAt) ? signal.occurredAt() : messageScheduledAt;
        assertThat(signal.availableAt()).isCloseTo(expectedAvailableAt, within(1, ChronoUnit.MICROS));
    }

    private static JobDispatchResult deliver(ConfigurableApplicationContext operations, StoredSignal signal) {
        // 브로커 없이 outbox 신호를 실제 워커에 직접 전달한다.
        JobRunMessage message = signal.message();
        return operations.getBean(JobWorkerUseCase.class).dispatch(Long.parseLong(message.jobId()), message.attempt(), message.type());
    }

    private static JsonNode list(HttpClient http, String productUrl, long memberId) throws Exception {
        return send(http, productUrl, memberId, LIST, null, 200);
    }

    private static JsonNode send(HttpClient http, String url, long memberId, String path, String content, int status) throws Exception {
        return JSON.readTree(exchange(http, url, memberId, path, content, status).body()).path("dataBody");
    }

    private static HttpResponse<String> exchange(HttpClient http, String url, long memberId, String path, String content, int status) throws Exception {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(memberId, MemberRole.ADMIN).tokenValue();
        var request = HttpRequest.newBuilder(URI.create(url + path)).timeout(Duration.ofSeconds(15))
            .header("Authorization", "Bearer " + token);
        if (content != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(content));
        }
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s 응답: %s", path, response.body()).isEqualTo(status);
        return response;
    }

    private static JsonNode item(JsonNode list, long sku) {
        for (JsonNode row : list.at("/suggestions/contents")) {
            if (Long.toString(sku).equals(row.path("skuId").stringValue())) {
                return row;
            }
        }
        throw new AssertionError("추천 목록에 합성 SKU " + sku + "가 없습니다.");
    }

    private static String loopback(int port) {
        return "http://127.0.0.1:" + port;
    }

    private static void seedRecommendations(JdbcTemplate jdbc, Instant generation) {
        jdbc.update("""
            insert into product.product
              (id, created_at, updated_at, category_id, name, custom_order, preorder, sale_price_amount, sale_price_currency, sale_status, version, visible)
            values (815, current_timestamp, current_timestamp, 1, '합성 상품', false, false, 0, 'KRW', 'ON_SALE', 0, true)
            """);
        jdbc.update("""
            insert into product.reorder_snapshot_state
              (name, created_at, updated_at, calculated_at, sales_window_days, safety_days, cover_days, sku_count)
            values ('DEFAULT', current_timestamp, current_timestamp, ?, 28, 7, 14, 2)
            """, Timestamp.from(generation));
        seedSku(jdbc, SKU, "", 25);
        seedSku(jdbc, OTHER_SKU, "1", 18);
    }

    private static void seedSku(JdbcTemplate jdbc, long sku, String optionKey, int recommendation) {
        jdbc.update("""
            insert into product.sku
              (id, created_at, updated_at, product_id, option_value_key, additional_price_amount, additional_price_currency, sale_status)
            values (?, current_timestamp, current_timestamp, 815, ?, 0, 'KRW', 'ON_SALE')
            """, sku, optionKey);
        jdbc.update("""
            insert into product.reorder_suggestion
              (sku_id, created_at, updated_at, available_quantity, effective_days, incoming_quantity, lead_time_days, lead_time_source,
               net_sold_quantity, previous_sold_quantity, recent_sold_quantity, recommended_quantity, reorder_point_quantity,
               status, status_rank, uncertainties)
            values (?, current_timestamp, current_timestamp, 4, 21, 2, 14, 'SKU', 10, 3, 6, ?, 20, 'REORDER_NOW', 0, '')
            """, sku, recommendation);
    }

    private static void advanceGeneration(JdbcTemplate jdbc, Instant generation) {
        assertThat(jdbc.update("update product.reorder_snapshot_state set calculated_at = ? where name = 'DEFAULT'", Timestamp.from(generation))).isOne();
    }

    private record StoredSignal(JobRunMessage message, Instant occurredAt, Instant availableAt) {
    }

    private record ProductProcess(Process process, Path output) implements AutoCloseable {

        @Override
        public void close() throws InterruptedException {
            process.destroy();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StubAi {

        @Bean
        @Primary
        AiClient roundtripAiClient() {
            AiClient stub = mock(AiClient.class);
            when(stub.completeSingleDispatch(any(), any(), any(), any())).thenAnswer(call ->
                new AiStructuredResult<>(JSON.readValue("{\"explanation\":\"" + EXPLANATION + "\"}", (Class<?>) call.getArgument(1)),
                    "test-small", AiUsage.ZERO, "completed", "synthetic-response"));
            return stub;
        }
    }
}
