package com.commercefoundry.domainlayer.supportquality;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commercefoundry.domainlayer.job.application.info.JobDispatchResult;
import com.commercefoundry.domainlayer.job.application.port.in.JobWorkerUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobSchedulePlannerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.supportquality.adapter.in.scheduler.SupportDailyQualityRebuildScheduler;
import com.commercefoundry.domainlayer.supportquality.application.service.SupportDailyQualityRebuildScheduleFacade;
import com.commercefoundry.domainlayer.supportquality.application.service.processor.SupportDailyQualityRebuildJobProcessor;
import com.commercefoundry.domainlayer.supportquality.config.SupportQualityScheduleConfig;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "commerce.messaging.enabled=false",
    "operations.jobs.worker.enabled=false",
    "operations.jobs.planner.enabled=true",
    "operations.jobs.planner.initial-delay=1h",
    "operations.jobs.planner.catch-up=10m",
    "operations.jobs.lease-sweep.initial-delay=1h",
    "operations.support-quality.schedule.enabled=true",
    "operations.support-quality.schedule.daily-at=00:07"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class SupportDailyQualityRebuildPostgresTest {

    private static final String TYPE = SupportDailyQualityRebuildJobProcessor.TYPE;
    private static final String PATH = "/internal/v1/support/metrics/daily-rebuilds";
    private static final String VALID_RESPONSE = """
        {"dataHeader":{"success":true},"dataBody":null}
        """;
    private static final String SENSITIVE_REMOTE_TEXT = "synthetic-private-response-sentinel";
    private static final WireMockServer SUPPORT = new WireMockServer(wireMockConfig().bindAddress("127.0.0.1").dynamicPort());

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private SupportDailyQualityRebuildScheduler scheduler;
    @Autowired private JobSchedulePlannerProcessor planner;
    @Autowired private JobProperties jobProperties;
    @Autowired private JobWorkerUseCase worker;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MutableClock clock;
    @Autowired private ObjectMapper mapper;
    @Autowired private CircuitBreakerRegistry circuits;

    @DynamicPropertySource
    static void wireMockUrl(DynamicPropertyRegistry registry) {
        SUPPORT.start();
        registry.add("spring.cloud.openfeign.client.config.supportDailyQualityRebuildClient.url", SUPPORT::baseUrl);
    }

    @AfterAll
    static void stopWireMock() {
        SUPPORT.stop();
    }

    @BeforeEach
    void resetSupport() {
        SUPPORT.resetAll();
        circuits.circuitBreaker("support-daily-quality-rebuild").reset();
    }

    @Test
    void lateSeoulMonthBoundaryTickRetriesThePersistedCutoffAndKeepsOneCompletedJob(CapturedOutput output) {
        String metricDate = "2026-11-30";
        Instant slot = Instant.parse("2026-11-30T15:07:00Z");
        String body = """
            {"metricDate":"2026-11-30","asOf":"2026-11-30T15:07:00Z"}
            """;

        clock.now = slot.minusSeconds(1);
        scheduler.registerDue();
        assertThat(jobs.existsByDedupKey(TYPE, key(metricDate))).isFalse();
        assertThat(jobs.existsByDedupKey(TYPE, key("2026-11-29"))).isFalse();

        clock.now = slot.plusSeconds(60);
        scheduler.registerDue();
        scheduler.registerDue();
        Job queued = activeJob(metricDate);
        assertThat(queued.requestedByMemberId()).isNull();
        assertThat(queued.scheduledAt()).isEqualTo(slot);
        assertThat(mapper.readTree(queued.payloadJson())).isEqualTo(mapper.readTree(body));
        assertThat(runSignals(queued.id())).isOne();
        SUPPORT.verify(0, postRequestedFor(urlEqualTo(PATH)));

        SUPPORT.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(503).withBody(SENSITIVE_REMOTE_TEXT)));
        assertThat(worker.dispatch(queued.id(), 0, TYPE)).isEqualTo(JobDispatchResult.STARTED);
        Job retry = awaitState(queued.id(), JobStatus.QUEUED, 1);
        assertThat(retry.errorCode()).isEqualTo("SUPPORT_QUALITY_REBUILD_UNAVAILABLE");
        assertThat(circuits.circuitBreaker("support-daily-quality-rebuild").getMetrics().getNumberOfFailedCalls()).isOne();
        assertThat(retry.errorMessage()).isNull();
        assertThat(retry.scheduledAt()).isAfter(clock.instant());
        assertThat(retry.payloadJson()).isEqualTo(queued.payloadJson());
        assertThat(runSignals(queued.id())).isEqualTo(2);
        SUPPORT.verify(1, postRequestedFor(urlEqualTo(PATH)).withRequestBody(equalToJson(body)));

        SUPPORT.stubFor(post(urlEqualTo(PATH)).willReturn(okJson(VALID_RESPONSE)));
        clock.now = retry.scheduledAt();
        assertThat(worker.dispatch(queued.id(), 1, TYPE)).isEqualTo(JobDispatchResult.STARTED);
        Job succeeded = awaitState(queued.id(), JobStatus.SUCCEEDED, 2);
        assertThat(succeeded.errorCode()).isNull();
        assertThat(succeeded.resultJson()).isNull();

        SUPPORT.verify(2, postRequestedFor(urlEqualTo(PATH)).withRequestBody(equalToJson(body)));
        var requests = SUPPORT.findAll(postRequestedFor(urlEqualTo(PATH)));
        var decoder = InternalTokenDecoderFactory.create(TestServiceTokens.properties("support-service"), Clock.systemUTC());
        for (var request : requests) {
            var headers = request.getHeaders().getHeader("Authorization").values();
            assertThat(headers).hasSize(1);
            String header = headers.getFirst();
            assertThat(header).startsWith("Bearer ");
            var token = decoder.decode(header.substring(7));
            assertThat(token.getAudience()).containsExactly("support-service");
            assertThat(token.getClaimAsString("iss")).isEqualTo("operations-service");
            assertThat(output.getAll()).doesNotContain(header);
        }

        scheduler.registerDue();
        var rescheduled = new SupportDailyQualityRebuildScheduleFacade(planner, jobProperties,
            new SupportQualityScheduleConfig.Schedule(true, LocalTime.of(0, 9)), clock, mapper);
        clock.now = slot.plusSeconds(120);
        assertThat(rescheduled.registerDue()).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from operations.job where type = ? and dedup_key = ?", Integer.class, TYPE, key(metricDate))).isOne();
        assertThat(runSignals(queued.id())).isEqualTo(2);
        assertThat(output.getAll()).doesNotContain(SENSITIVE_REMOTE_TEXT);
    }

    @Test
    void retryAfterOnForbiddenIsTerminalAndUnlogged(CapturedOutput output) {
        clock.now = Instant.parse("2026-12-01T15:07:00Z");
        SUPPORT.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(403)
            .withHeader("Retry-After", "10").withBody(SENSITIVE_REMOTE_TEXT)));
        assertTerminal("2026-12-01", "SUPPORT_QUALITY_REBUILD_REJECTED");
        assertThat(circuits.circuitBreaker("support-daily-quality-rebuild").getMetrics().getNumberOfBufferedCalls()).isZero();
        assertThat(output.getAll()).doesNotContain(SENSITIVE_REMOTE_TEXT);
    }

    @Test
    void successWithoutExplicitNullBodyIsTerminal() {
        clock.now = Instant.parse("2026-12-02T15:07:00Z");
        SUPPORT.stubFor(post(urlEqualTo(PATH)).willReturn(okJson("""
            {"dataHeader":{"success":true}}
            """)));
        assertTerminal("2026-12-02", "SUPPORT_QUALITY_REBUILD_INVALID_RESPONSE");
    }

    @Test
    void successEnvelopeWithAnotherHttpStatusIsTerminal() {
        clock.now = Instant.parse("2026-12-03T15:07:00Z");
        SUPPORT.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(201)
            .withHeader("Content-Type", "application/json").withBody(VALID_RESPONSE)));
        assertTerminal("2026-12-03", "SUPPORT_QUALITY_REBUILD_INVALID_RESPONSE");
    }

    @Test
    void successWithErrorInTheHeaderIsTerminal() {
        clock.now = Instant.parse("2026-12-04T15:07:00Z");
        SUPPORT.stubFor(post(urlEqualTo(PATH)).willReturn(okJson("""
            {"dataHeader":{"success":true,"resultCode":"SUPPORT_100"},"dataBody":null}
            """)));
        assertTerminal("2026-12-04", "SUPPORT_QUALITY_REBUILD_INVALID_RESPONSE");
    }

    @Test
    void retryAfterOnUnexpectedStatusIsTerminal() {
        clock.now = Instant.parse("2026-12-05T15:07:00Z");
        SUPPORT.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(304).withHeader("Retry-After", "10")));
        assertTerminal("2026-12-05", "SUPPORT_QUALITY_REBUILD_INVALID_RESPONSE");
    }

    private void assertTerminal(String metricDate, String errorCode) {
        scheduler.registerDue();
        Job queued = activeJob(metricDate);
        assertThat(worker.dispatch(queued.id(), 0, TYPE)).isEqualTo(JobDispatchResult.STARTED);
        Job failure = awaitState(queued.id(), JobStatus.FAILED, 1);
        assertThat(failure.errorCode()).isEqualTo(errorCode);
        assertThat(failure.errorMessage()).isNull();
        assertThat(runSignals(queued.id())).isOne();
        SUPPORT.verify(1, postRequestedFor(urlEqualTo(PATH)));
    }

    private Job activeJob(String metricDate) {
        return jobs.findActiveByDedupKey(TYPE, key(metricDate)).orElseThrow();
    }

    private Job awaitState(long id, JobStatus status, int attempt) {
        return await().atMost(Duration.ofSeconds(10)).until(
            () -> jobs.findById(id).orElseThrow(), job -> job.status() == status && job.attempt() == attempt
        );
    }

    private int runSignals(long id) {
        return jdbc.queryForObject("select count(*) from operations.outbox where event_type = ? and aggregate_id = ?",
            Integer.class, JobRunMessage.EVENT_TYPE, Long.toString(id));
    }

    private static String key(String metricDate) {
        return "support-daily-quality:" + metricDate;
    }

    @TestConfiguration
    static class ClockConfig {

        @Bean
        @Primary
        MutableClock supportRebuildClock() {
            return new MutableClock();
        }
    }

    static final class MutableClock extends Clock {

        private volatile Instant now = Instant.parse("2026-11-30T15:07:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
