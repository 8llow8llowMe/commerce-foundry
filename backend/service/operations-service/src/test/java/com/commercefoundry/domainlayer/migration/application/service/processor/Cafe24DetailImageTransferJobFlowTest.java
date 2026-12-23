package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobRegistration;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter.Cafe24DetailImageTransferPresenter;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24DetailImageStorageConfig;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageTransferRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort.Source;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort.Sources;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.service.Cafe24DetailImageTransferAdminFacade;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Failed;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Staged;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Truncated;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.RawResponse;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.storage.config.StoragePropertiesConfig;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

/** #678 취득 작업의 등록과 실행. 원본 서버는 합성 전송이고 저장소는 설정 클래스가 만든 클라이언트로 루프백 HTTP 에 붙는다. */
@Timeout(60)
class Cafe24DetailImageTransferJobFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");
    private static final long MEMBER_ID = 12L;
    private static final long PRODUCT_ID = 7301L;
    private static final String KEY = "detail-image-request-0001";
    private static final String SOURCE_BASE = "https://images.example.com/detail/";
    private static final String MEDIA_BASE = "https://media.example.com";
    private static final String BUCKET = "detail-fixture";
    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private static final byte[] JPEG = HexFormat.of().parseHex("ffd8ff01");
    private static final String PNG_KEY = "products/migrated/" + sha256(PNG) + ".png";
    private static final String JPEG_KEY = "products/migrated/" + sha256(JPEG) + ".jpg";

    private final JobRegistrationProcessor jobs = mock(JobRegistrationProcessor.class);
    private final Cafe24DetailImageSourceQueryPort products = mock(Cafe24DetailImageSourceQueryPort.class);
    private final Map<String, byte[]> images = new HashMap<>();
    private final Execution execution = new Execution();
    private LoopbackS3 server;

    @BeforeEach
    void start() throws IOException {
        server = new LoopbackS3();
        images.put("1.png", PNG);
        images.put("2.jpg", JPEG);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void registersOncePerProductWithoutReadingOrCarryingSourceUrls() {
        given(jobs.register(any())).willAnswer(call -> new JobRegistration(job(call.getArgument(0)), true));

        try (var audit = mockStatic(AdminAuditLog.class)) {
            audit.when(() -> AdminAuditLog.target("job", 42L)).thenReturn("job:42");
            assertThat(facade(true).register(command(MEMBER_ID, KEY)).jobId()).isEqualTo("42");
            audit.verify(() -> AdminAuditLog.write("CAFE24_DETAIL_IMAGE_TRANSFER_REGISTER", MEMBER_ID, "job:42", true));
        }

        var request = prepare(MEMBER_ID, KEY);
        assertThat(request.type()).isEqualTo("CAFE24_DETAIL_IMAGE_TRANSFER");
        assertThat(request.dedupKey()).isEqualTo("cafe24-detail-image-transfer:7301");
        assertThat(request.requestedByMemberId()).isEqualTo(MEMBER_ID);
        assertThat(JSON.readTree(request.payloadJson()).propertyNames()).containsExactlyInAnyOrder("memberId", "productId", "requestKeySha256");
        assertThat(request.payloadJson()).doesNotContain(KEY, "http");
        verifyNoInteractions(products);
    }

    @Test
    void replaysTheActiveJobOnlyForTheSameActorAndKey() {
        var active = job(prepare(MEMBER_ID, KEY));
        given(jobs.register(any())).willReturn(new JobRegistration(active, false));
        assertReplayedOnlyForTheSameRequest();

        // 동시 등록에서 져서 이긴 작업을 다시 읽은 경우도 같다.
        given(jobs.register(any())).willThrow(new JobException(JobErrorCode.JOB_DEDUP_CONFLICT));
        given(jobs.findActiveByDedupKey("CAFE24_DETAIL_IMAGE_TRANSFER", "cafe24-detail-image-transfer:7301")).willReturn(Optional.of(active));
        assertReplayedOnlyForTheSameRequest();
    }

    private void assertReplayedOnlyForTheSameRequest() {
        assertThat(facade(true).register(command(MEMBER_ID, KEY)).jobId()).isEqualTo("42");
        assertRejected(facade(true), command(MEMBER_ID, "detail-image-request-0002"), MigrationErrorCode.DETAIL_IMAGE_TRANSFER_IN_PROGRESS);
        assertRejected(facade(true), command(MEMBER_ID + 1, KEY), MigrationErrorCode.DETAIL_IMAGE_TRANSFER_IN_PROGRESS);
    }

    @Test
    void rejectsAndAuditsRegistrationWhileDisabled() {
        try (var audit = mockStatic(AdminAuditLog.class)) {
            assertRejected(facade(false), command(MEMBER_ID, KEY), MigrationErrorCode.DETAIL_IMAGE_DISABLED);
            audit.verify(() -> AdminAuditLog.write("CAFE24_DETAIL_IMAGE_TRANSFER_REGISTER", MEMBER_ID, null, false));
        }
        verifyNoInteractions(jobs);
    }

    @Test
    void hidesTheCauseOfARegistrationFailure() {
        given(jobs.register(any())).willThrow(new IllegalStateException("synthetic database detail"));
        given(jobs.findActiveByDedupKey(any(), any())).willReturn(Optional.empty()).willThrow(new JobException(JobErrorCode.JOB_DEDUP_CONFLICT));

        var logs = logsOf(Cafe24DetailImageTransferAdminFacade.class, () -> {
            assertRejected(facade(true), command(MEMBER_ID, KEY), MigrationErrorCode.DETAIL_IMAGE_TRANSFER_UNAVAILABLE);
            assertRejected(facade(true), command(MEMBER_ID, KEY), MigrationErrorCode.DETAIL_IMAGE_TRANSFER_UNAVAILABLE);
        });
        assertThat(logs).containsExactly("cafe24 detail image transfer registration failed. causeTypes=[IllegalStateException]",
            "cafe24 detail image transfer registration failed. causeTypes=[IllegalStateException, JobException]");
    }

    @Test
    void stagesEachSourceAndSucceedsWithRecordedFailures() {
        givenSources(false, "1.png", "missing.png", "2.jpg");

        run(true, 20, handler -> {
            var outcome = handler.execute(execution);

            var result = JSON.readValue(outcome.resultJson(), Cafe24DetailImageTransferResult.class);
            assertThat(result).isEqualTo(new Cafe24DetailImageTransferResult(1, "7301", 3,
                List.of(new Staged(hash("1.png"), PNG_KEY), new Staged(hash("2.jpg"), JPEG_KEY)),
                List.of(new Failed(hash("missing.png"), "FETCH", "RESPONSE_STATUS")), new Truncated(false, false)));
            assertThat(JSON.readTree(outcome.resultJson()).propertyNames())
                .containsExactly("schemaVersion", "productId", "productVersion", "staged", "failed", "truncated");
            assertThat(outcome.resultJson()).doesNotContain("http", "example.com");
            assertThat(result.toString() + result.staged() + outcome + outcome.file()).doesNotContain("http", "products/migrated");

            assertThat(outcome.file().sensitive()).isTrue();
            assertThat(outcome.file().fileName()).isEqualTo("cafe24-detail-image-transfer.json");
            var review = JSON.readTree(outcome.file().bytes());
            assertThat(review.path("items").get(0).path("source").stringValue()).isEqualTo(SOURCE_BASE + "1.png");
            assertThat(review.path("items").get(0).path("managedUrl").stringValue()).isEqualTo(MEDIA_BASE + "/" + PNG_KEY);
            assertThat(review.path("items").get(1).path("status").stringValue()).isEqualTo("FAILED");
            assertThat(review.path("items").get(1).has("managedUrl")).isFalse();
            assertThat(execution.messages).contains("이미지 1/3 준비 중", "이미지 3/3 준비 중", "준비 2건 · 실패 1건, 결과 정리 중")
                .noneMatch(message -> message.contains("http") || message.contains("products/"));

            assertThat(server.objects).containsOnlyKeys(PNG_KEY, JPEG_KEY);
            assertThat(server.requests.stream().filter("PUT"::equals)).hasSize(2);
            int firstRun = server.requests.size();
            assertThat(handler.execute(execution).resultJson()).isEqualTo(outcome.resultJson());
            assertThat(server.requests.subList(firstRun, server.requests.size())).doesNotContain("PUT");
        });
    }

    /** 쓰기 경합에서 지고 HEAD 가 방금 생긴 객체를 매번 한 번씩 놓치는 경우가 원본당 최다 호출이다. */
    @Test
    void reachesExactlyTheStorageCallCountTheTimeBudgetAssumes() {
        givenSources(false, "1.png");
        server.anotherWriterWins = true;
        server.missedHeads = Set.of(2, 4);

        run(true, 20, handler -> assertThat(JSON.readValue(handler.execute(execution).resultJson(), Cafe24DetailImageTransferResult.class).staged())
            .containsExactly(new Staged(hash("1.png"), PNG_KEY)));

        assertThat(server.requests).containsExactly("HEAD", "GET", "PUT", "HEAD", "GET", "HEAD", "GET", "HEAD", "GET", "HEAD")
            .hasSize(Cafe24DetailImageProperties.STORAGE_CALLS_PER_SOURCE);
    }

    @Test
    void succeedsWithAnEmptyResultWhenThereAreNoSources() {
        givenSources(true);

        run(true, 20, handler -> {
            var result = JSON.readValue(handler.execute(execution).resultJson(), Cafe24DetailImageTransferResult.class);

            assertThat(result.staged()).isEmpty();
            assertThat(result.failed()).isEmpty();
            assertThat(result.truncated()).isEqualTo(new Truncated(true, false));
        });
        assertThat(server.requests).isEmpty();
    }

    @Test
    void leavesSourcesBeyondTheJobLimitAndReportsWhichLimitCut() {
        givenSources(false, "1.png", "2.jpg");

        run(true, 1, handler -> {
            var result = JSON.readValue(handler.execute(execution).resultJson(), Cafe24DetailImageTransferResult.class);

            assertThat(result.staged()).containsExactly(new Staged(hash("1.png"), PNG_KEY));
            assertThat(result.failed()).isEmpty();
            assertThat(result.truncated()).isEqualTo(new Truncated(false, true));
        });
    }

    @Test
    void retriesWhenNothingIsStagedAndEveryFailureIsTransient() {
        givenSources(false, "1.png", "2.jpg");
        server.unavailable = true;

        run(true, 20, handler -> assertThat(logsOf(Cafe24DetailImageTransferJobProcessor.class,
            () -> assertFailed(handler, MigrationErrorCode.DETAIL_IMAGE_NOTHING_STAGED, true)))
            .containsExactly("cafe24 detail images not staged. jobId=42, productId=7301, failures={STAGE.STORAGE_UNCONFIRMED=2}"));
    }

    @Test
    void doesNotRetryPartialSuccessOrPermanentFailures() {
        run(true, 20, handler -> {
            givenSources(false, "timeout.png", "missing.png");
            assertThat(JSON.readValue(handler.execute(execution).resultJson(), Cafe24DetailImageTransferResult.class).failed())
                .extracting(Failed::reason).containsExactly("EXCHANGE_FAILED", "RESPONSE_STATUS");

            givenSources(false, "timeout.png", "1.png");
            assertThat(JSON.readValue(handler.execute(execution).resultJson(), Cafe24DetailImageTransferResult.class).staged()).hasSize(1);

            givenSources(false, "timeout.png", "busy.png");
            assertThat(logsOf(Cafe24DetailImageTransferJobProcessor.class, () -> assertFailed(handler, MigrationErrorCode.DETAIL_IMAGE_NOTHING_STAGED, true)))
                .containsExactly("cafe24 detail images not staged. jobId=42, productId=7301, failures={FETCH.EXCHANGE_FAILED=1, FETCH.RESPONSE_UNAVAILABLE=1}");
        });
    }

    @Test
    void refusesSourcesOutsideTheAllowedHosts() {
        String outside = "https://internal.example.org/1.png";
        given(products.findSources(PRODUCT_ID)).willReturn(new Sources(PRODUCT_ID, 3, List.of(new Source(sha256(outside), outside)), false));

        run(true, 20, handler -> assertThat(JSON.readValue(handler.execute(execution).resultJson(), Cafe24DetailImageTransferResult.class).failed())
            .containsExactly(new Failed(sha256(outside), "FETCH", "HOST_NOT_ALLOWED")));
    }

    @Test
    void stopsBeforeTheNextSourceOnCancellationOrLeaseLoss() {
        givenSources(false, "1.png", "2.jpg");
        execution.stopAt = "이미지 2/2 준비 중";

        run(true, 20, handler -> assertThat(logsOf(Cafe24DetailImageTransferJobProcessor.class,
            () -> assertThatThrownBy(() -> handler.execute(execution)).isInstanceOf(JobCancelledException.class)))
            .containsExactly("cafe24 detail image staged. jobId=42, storageKey=" + PNG_KEY));

        assertThat(server.objects).containsOnlyKeys(PNG_KEY);
    }

    @Test
    void reportsLookupFailuresWithTheirRetryDecision() {
        var retryable = Map.of(MigrationErrorCode.DETAIL_IMAGE_PRODUCT_DISABLED, false, MigrationErrorCode.DETAIL_IMAGE_PRODUCT_NOT_FOUND, false,
            MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED, false, MigrationErrorCode.DETAIL_IMAGE_SOURCES_UNAVAILABLE, true);

        run(true, 20, handler -> retryable.forEach((code, expected) -> {
            reset(products);
            given(products.findSources(PRODUCT_ID)).willThrow(new MigrationException(code));
            assertFailed(handler, code, expected);
            assertThat(handler.failureNotice(code.getCode())).isEqualTo(code.getMessage());
        }));
    }

    @Test
    void failsWithoutRetryWhenDisabledOrThePayloadIsUnreadable() {
        run(false, 20, handler -> assertFailed(handler, MigrationErrorCode.DETAIL_IMAGE_DISABLED, false));

        execution.payload = "{\"memberId\":12,\"productId\":7301,\"requestKeySha256\":\"x\",\"source\":\"later\"}";
        run(true, 20, handler -> assertFailed(handler, MigrationErrorCode.DETAIL_IMAGE_TRANSFER_UNAVAILABLE, false));
        verifyNoInteractions(products);
    }

    private void assertFailed(Cafe24DetailImageTransferJobProcessor handler, MigrationErrorCode code, boolean retryable) {
        var failure = catchThrowableOfType(JobExecutionException.class, () -> handler.execute(execution));
        assertThat(failure.getErrorCode()).isEqualTo(code.getCode());
        assertThat(failure.isRetryable()).isEqualTo(retryable);
        assertThat(failure).hasMessage(code.getMessage()).hasNoCause();
    }

    private static void assertRejected(Cafe24DetailImageTransferAdminFacade facade, Cafe24DetailImageTransferRegisterCommand command, MigrationErrorCode code) {
        var failure = catchThrowableOfType(MigrationException.class, () -> facade.register(command));
        assertThat(failure.getErrorCode()).isEqualTo(code);
        assertThat(failure).hasNoCause();
    }

    private Cafe24DetailImageTransferAdminFacade facade(boolean enabled) {
        return new Cafe24DetailImageTransferAdminFacade(registration(enabled), jobs, new Cafe24DetailImageTransferPresenter());
    }

    private static Cafe24DetailImageTransferRegistrationProcessor registration(boolean enabled) {
        return new Cafe24DetailImageTransferRegistrationProcessor(
            new Cafe24DetailImageProperties(enabled, null, null, 0, null, null, null, null, null, null), JSON);
    }

    private static JobRequest prepare(long memberId, String key) {
        return registration(true).prepare(command(memberId, key));
    }

    private static Cafe24DetailImageTransferRegisterCommand command(long memberId, String key) {
        return new Cafe24DetailImageTransferRegisterCommand(memberId, key, PRODUCT_ID);
    }

    private static Job job(JobRequest request) {
        return Job.register(42L, request.type(), request.payloadJson(), request.dedupKey(), request.requestedByMemberId(), 0, NOW, 3);
    }

    private void givenSources(boolean truncated, String... names) {
        given(products.findSources(PRODUCT_ID)).willReturn(new Sources(PRODUCT_ID, 3,
            IntStream.range(0, names.length).mapToObj(i -> new Source(hash(names[i]), SOURCE_BASE + names[i])).toList(), truncated));
    }

    /** 설정 클래스가 만든 저장 어댑터를 그대로 쓰고 이름 해석과 원본 전송만 합성으로 바꾼다. */
    private void run(boolean enabled, int maxSources, Consumer<Cafe24DetailImageTransferJobProcessor> scenario) {
        String prefix = Cafe24DetailImageProperties.PREFIX + ".";
        new ApplicationContextRunner().withUserConfiguration(Cafe24DetailImageStorageConfig.class, StoragePropertiesConfig.class).withPropertyValues(
            "storage.enabled=true",
            prefix + "enabled=" + enabled, prefix + "allowed-hosts=images.example.com", prefix + "media-base-url=" + MEDIA_BASE,
            prefix + "max-sources=" + maxSources, prefix + "max-run-duration=30m",
            prefix + "dns-timeout=3s", prefix + "connect-timeout=3s", prefix + "read-timeout=5s", prefix + "call-timeout=20s",
            prefix + "storage.endpoint=" + server.endpoint(), prefix + "storage.region=us-east-1", prefix + "storage.bucket=" + BUCKET,
            prefix + "storage.access-key=synthetic-access", prefix + "storage.secret-key=synthetic-secret",
            prefix + "storage.connect-timeout=2s", prefix + "storage.read-timeout=5s", prefix + "storage.api-call-timeout=6s"
        ).run(context -> {
            assertThat(context).hasNotFailed();
            var properties = context.getBean(Cafe24DetailImageProperties.class);
            var staging = new Cafe24DetailImageStagingProcessor(properties, context.getBeanProvider(Cafe24ManagedImageStoragePort.class).getIfAvailable(),
                host -> List.of(InetAddress.getByAddress(new byte[]{(byte) 151, 88, 44, 11})), request -> respond(request.requestTarget()));
            var handler = new Cafe24DetailImageTransferJobProcessor(properties, products, staging, JSON);
            assertThat(handler.options().maxConcurrencyPerInstance()).isOne();
            assertThat(handler.options().maxRunDuration()).isEqualTo(Duration.ofMinutes(30));
            scenario.accept(handler);
        });
    }

    private RawResponse respond(String target) throws IOException {
        String name = target.substring(target.lastIndexOf('/') + 1);
        if (name.startsWith("timeout")) {
            throw new IOException("synthetic timeout");
        }
        if (name.startsWith("busy")) {
            return new RawResponse(503, 0L, null, new ByteArrayInputStream(new byte[0]));
        }
        byte[] body = images.get(name);
        return body == null ? new RawResponse(404, 0L, null, new ByteArrayInputStream(new byte[0]))
            : new RawResponse(200, (long) body.length, null, new ByteArrayInputStream(body));
    }

    private static List<String> logsOf(Class<?> type, Runnable action) {
        var logger = (Logger) LoggerFactory.getLogger(type);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private static String hash(String name) {
        return sha256(SOURCE_BASE + name);
    }

    private static String sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final class Execution implements JobExecution {

        private final List<String> messages = new ArrayList<>();
        private String payload = prepare(MEMBER_ID, KEY).payloadJson();
        private String stopAt;

        @Override
        public long jobId() {
            return 42L;
        }

        @Override
        public String type() {
            return Cafe24DetailImageTransferJobProcessor.TYPE;
        }

        @Override
        public String workerId() {
            return "worker";
        }

        @Override
        public int attempt() {
            return 1;
        }

        @Override
        public String payloadJson() {
            return payload;
        }

        @Override
        public Instant startedAt() {
            return NOW;
        }

        @Override
        public void checkpoint(int percent, String message) {
            assertThat(percent).isBetween(0, 100);
            messages.add(message);
            if (message.equals(stopAt)) {
                throw new JobCancelledException(JobCancelledException.Reason.LEASE_LOST);
            }
        }

        @Override
        public boolean isCancelRequested() {
            return false;
        }
    }

    /** 조건부 쓰기와 버전 고정 읽기만 흉내 내는 루프백 저장소. */
    private static final class LoopbackS3 implements AutoCloseable {

        private final HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        private final List<String> requests = new CopyOnWriteArrayList<>();
        private final AtomicInteger heads = new AtomicInteger();
        private volatile boolean unavailable;
        private volatile boolean anotherWriterWins;
        /** 객체가 있어도 404 로 답할 HEAD 의 순번(1부터). */
        private volatile Set<Integer> missedHeads = Set.of();

        LoopbackS3() throws IOException {
            http.createContext("/" + BUCKET + "/", this::handle);
            http.start();
        }

        String endpoint() {
            return "http://127.0.0.1:" + http.getAddress().getPort();
        }

        private void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                String method = exchange.getRequestMethod();
                String key = exchange.getRequestURI().getPath().substring(BUCKET.length() + 2);
                requests.add(method);
                byte[] body = exchange.getRequestBody().readAllBytes();
                byte[] stored = objects.get(key);
                if (unavailable) {
                    error(exchange, method, 503, "SlowDown");
                } else if (method.equals("PUT")) {
                    if (anotherWriterWins) {
                        objects.put(key, body);
                    }
                    if (!"*".equals(exchange.getRequestHeaders().getFirst("If-None-Match")) || objects.putIfAbsent(key, body) != null) {
                        error(exchange, method, 412, "PreconditionFailed");
                        return;
                    }
                    exchange.getResponseHeaders().set("ETag", eTag(body));
                    exchange.sendResponseHeaders(200, -1);
                } else if (method.equals("HEAD") && missedHeads.contains(heads.incrementAndGet()) || stored == null) {
                    error(exchange, method, 404, "NoSuchKey");
                } else {
                    exchange.getResponseHeaders().set("ETag", eTag(stored));
                    exchange.getResponseHeaders().set("Content-Type", key.endsWith(".png") ? "image/png" : "image/jpeg");
                    if (method.equals("HEAD")) {
                        exchange.getResponseHeaders().set("Content-Length", Integer.toString(stored.length));
                        exchange.sendResponseHeaders(200, -1);
                    } else {
                        exchange.sendResponseHeaders(200, stored.length);
                        exchange.getResponseBody().write(stored);
                    }
                }
            }
        }

        private static String eTag(byte[] body) {
            return "\"" + sha256(body) + "\"";
        }

        private static void error(HttpExchange exchange, String method, int status, String code) throws IOException {
            if (method.equals("HEAD")) {
                exchange.sendResponseHeaders(status, -1);
                return;
            }
            byte[] body = ("<Error><Code>" + code + "</Code></Error>").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/xml");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }

        @Override
        public void close() {
            http.stop(0);
        }
    }
}
