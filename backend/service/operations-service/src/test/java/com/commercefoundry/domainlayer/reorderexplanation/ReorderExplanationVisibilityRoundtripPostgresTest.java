package com.commercefoundry.domainlayer.reorderexplanation;

import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.REORDER_EXPLANATION;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.OperationsServiceApplication;
import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiStructuredResult;
import com.commercefoundry.ai.client.AiUsage;
import com.commercefoundry.domainlayer.job.application.port.in.JobWorkerUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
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
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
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
    void returnsOnlyTheOwnersCurrentSkuExplanationAndKeepsTheListWhenTheLookupIsUnavailable() throws Exception {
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

                    String jobId = send(http, productUrl, OWNER, LIST + "/explanations", """
                        {"skuId":"%d","calculatedAt":"%s"}
                        """.formatted(SKU, generation), 202).path("jobId").stringValue();
                    JsonNode saved = finishJob(operations, jobId);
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
        int port = ((WebServerApplicationContext) operations).getWebServer().getPort();
        proxy.resetAll();
        proxy.stubFor(post(urlEqualTo(REGISTER)).willReturn(aResponse().proxiedFrom(loopback(port))));
        proxy.stubFor(post(urlEqualTo(RESULTS)).willReturn(aResponse().proxiedFrom(loopback(port))));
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
        var entries = operations.getBean(OutboxRepository.class).findAll().stream()
            .filter(row -> JobRunMessage.EVENT_TYPE.equals(row.getEventType()) && jobId.equals(row.getAggregateId()))
            .toList();
        assertThat(entries).hasSize(1);
        var codec = operations.getBean(EventEnvelopeCodec.class);
        JobRunMessage signal = codec.payload(codec.decode(entries.getFirst().getPayload()), JobRunMessage.class);
        assertThat(signal.type()).isEqualTo(REORDER_EXPLANATION);
        long id = Long.parseLong(signal.jobId());
        // Kafka는 기존 #1090의 합성 검증과 같이 저장된 작업 신호를 직접 전달한다.
        operations.getBean(JobWorkerUseCase.class).dispatch(id, signal.attempt(), signal.type());
        var jobs = operations.getBean(JobRepositoryPort.class);
        String result = await().atMost(Duration.ofSeconds(20)).until(
            () -> jobs.findSucceededResultJson(id, REORDER_EXPLANATION).orElse(null), json -> json != null);
        return JSON.readTree(result);
    }

    private static JsonNode list(HttpClient http, String productUrl, long memberId) throws Exception {
        return send(http, productUrl, memberId, LIST, null, 200);
    }

    private static JsonNode send(HttpClient http, String url, long memberId, String path, String content, int status) throws Exception {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(memberId, MemberRole.ADMIN).tokenValue();
        var request = HttpRequest.newBuilder(URI.create(url + path)).timeout(Duration.ofSeconds(15))
            .header("Authorization", "Bearer " + token);
        if (content != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(content));
        }
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s 응답: %s", path, response.body()).isEqualTo(status);
        return JSON.readTree(response.body()).path("dataBody");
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
