package com.commercefoundry.domainlayer.multipartupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadRetentionUseCase;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadSessionPort;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadSessionProcessor;
import com.commercefoundry.global.properties.MultipartUploadRetentionProperties;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.LoopbackTcpRelay;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ExpirationStatus;
import software.amazon.awssdk.services.s3.model.LifecycleRule;
import software.amazon.awssdk.services.s3.model.MultipartUpload;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.Tag;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 관리자 JWT, PostgreSQL 세션과 격리 MinIO를 연결한다. 조각은 합성 바이트다. */
@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "multipart-upload.enabled=true",
    "multipart-upload.issue-enabled=true",
    "multipart-upload.scan-request-enabled=true",
    "multipart-upload.scan-result-enabled=true",
    "multipart-upload.quarantine-retention.enabled=false",
    "multipart-upload.quarantine-retention.ready=24h",
    "multipart-upload.quarantine-retention.rejected=7d",
    "commerce.messaging.enabled=true",
    "commerce.messaging.namespace=commerce-foundry.test",
    "commerce.messaging.outbox.relay.enabled=false",
    "multipart-upload.part-size=5242880",
    "multipart-upload.image-max-bytes=6291456",
    "multipart-upload.video-max-bytes=6291456",
    "multipart-upload.owner-max-bytes=6291456",
    "multipart-upload.environment-max-bytes=6291456"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledWithDockerOrOnCi
@Testcontainers
@EmbeddedKafka(
    partitions = 1,
    bootstrapServersProperty = "spring.kafka.bootstrap-servers",
    topics = {
        MultipartUploadRoundTripTest.RESULT_TOPIC, MultipartUploadRoundTripTest.RESULT_TOPIC + ".dlt",
        "commerce-foundry.test.order.order-expired", "commerce-foundry.test.order.order-expired.dlt",
        "commerce-foundry.test.order.order-canceled", "commerce-foundry.test.order.order-canceled.dlt",
        "commerce-foundry.test.product.marketing-trigger", "commerce-foundry.test.product.marketing-trigger.dlt"
    },
    brokerProperties = {
        "offsets.topic.num.partitions=1", "offsets.topic.replication.factor=1", "group.initial.rebalance.delay.ms=0",
        "transaction.state.log.num.partitions=1", "transaction.state.log.replication.factor=1", "transaction.state.log.min.isr=1"
    }
)
class MultipartUploadRoundTripTest {

    static final String RESULT_TOPIC = "commerce-foundry.test.product.multipart-upload-scan-result";
    private static final String PATH = "/api/v1/admin/displays/multipart-uploads";
    private static final String BUCKET = "multipart-roundtrip-quarantine";
    private static final String ACCESS = "fixture-" + UUID.randomUUID().toString().substring(0, 8);
    private static final String SECRET = UUID.randomUUID().toString();
    private static final int MINIO_PORT = 9000;
    private static final int MIB = 1024 * 1024;
    private static final int PART_BYTES = 5 * 1024 * 1024;
    private static final int CAPACITY_BYTES = 6 * 1024 * 1024;
    private static final int LARGE_PNG_BYTES = 800 * MIB;
    private static final int LARGE_MP4_BYTES = 1024 * MIB;
    private static final int LARGE_PART_BYTES = 32 * MIB;
    private static final String RUN_LIFECYCLE = "CF_RUN_MULTIPART_LIFECYCLE";
    private static final String RUN_VERSIONED = "CF_RUN_MULTIPART_VERSIONED";
    private static final String RUN_VERSIONED_LARGE = "CF_RUN_MULTIPART_VERSIONED_LARGE";
    private static final boolean VERSIONED_LARGE = "1".equals(System.getenv(RUN_VERSIONED_LARGE));
    private static final String LARGE_PNG_PATH = "1".equals(System.getenv(RUN_LIFECYCLE))
        ? System.getenv("CF_MULTIPART_RETENTION_PNG") : null;
    private static final int RETENTION_PART_BYTES = LARGE_PNG_PATH == null ? PART_BYTES : LARGE_PART_BYTES;
    private static final int RETENTION_CAPACITY_BYTES = LARGE_PNG_PATH == null ? CAPACITY_BYTES : LARGE_PNG_BYTES + 1024;
    private static final Tag ELIGIBLE = Tag.builder().key("cf-retention").value("eligible-v1").build();
    private static final Duration IO_TIMEOUT = Duration.ofSeconds(20);
    private static final long OWNER = 7L;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

    @Container
    static final GenericContainer<?> MINIO = new GenericContainer<>(
        DockerImageName.parse(System.getenv().getOrDefault("CF_MULTIPART_RETENTION_MINIO_IMAGE",
            "bitnamilegacy/minio@sha256:6dabb4a2088c9a79908de3bc05f4586c23ad2182c8908e7e3acbf61c1467fb20")))
        .withCreateContainerCmdModifier(command -> command.withEntrypoint("minio"))
        .withCommand("server", "/tmp/minio-data", "--address", ":9000")
        .withEnv("MINIO_ROOT_USER", ACCESS).withEnv("MINIO_ROOT_PASSWORD", SECRET).withEnv("MINIO_CI_CD", "on")
        .withEnv("MINIO_SCANNER_SPEED", "fastest")
        .withExposedPorts(MINIO_PORT)
        .waitingFor(Wait.forHttp("/minio/health/ready").forPort(MINIO_PORT).withStartupTimeout(Duration.ofMinutes(2)));

    private static LoopbackTcpRelay relay;

    @Autowired private MockMvcTester mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MultipartUploadSessionProcessor sessions;
    @Autowired private MultipartUploadSessionPort sessionStore;
    @Autowired private MultipartUploadRetentionUseCase retention;
    @Autowired private MultipartUploadRetentionProperties retentionProperties;
    @Autowired private EmbeddedKafkaBroker kafka;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) {
        registry.add("multipart-upload.endpoint", MultipartUploadRoundTripTest::endpoint);
        registry.add("multipart-upload.presign-endpoint", MultipartUploadRoundTripTest::endpoint);
        registry.add("multipart-upload.bucket", () -> BUCKET);
        registry.add("multipart-upload.region", () -> Region.US_EAST_1.id());
        registry.add("multipart-upload.access-key", () -> ACCESS);
        registry.add("multipart-upload.secret-key", () -> SECRET);
        registry.add("multipart-upload.versioned-source-enabled", () -> VERSIONED_LARGE || "1".equals(System.getenv(RUN_VERSIONED)));
        if (VERSIONED_LARGE) {
            registry.add("multipart-upload.part-size", () -> LARGE_PART_BYTES);
            registry.add("multipart-upload.image-max-bytes", () -> LARGE_PNG_BYTES);
            registry.add("multipart-upload.video-max-bytes", () -> LARGE_MP4_BYTES);
            registry.add("multipart-upload.owner-max-bytes", () -> LARGE_MP4_BYTES);
            registry.add("multipart-upload.environment-max-bytes", () -> (long) LARGE_PNG_BYTES + LARGE_MP4_BYTES);
        } else if (LARGE_PNG_PATH != null) {
            registry.add("multipart-upload.part-size", () -> RETENTION_PART_BYTES);
            registry.add("multipart-upload.image-max-bytes", () -> LARGE_PNG_BYTES);
            registry.add("multipart-upload.video-max-bytes", () -> LARGE_PNG_BYTES);
            registry.add("multipart-upload.owner-max-bytes", () -> RETENTION_CAPACITY_BYTES);
            registry.add("multipart-upload.environment-max-bytes", () -> RETENTION_CAPACITY_BYTES);
        }
    }

    @BeforeAll
    static void createPrivateBucket() {
        try (S3Client storage = inspector()) {
            storage.createBucket(request -> request.bucket(BUCKET));
        }
    }

    @AfterAll
    static void closeRelay() throws IOException {
        if (relay != null) {
            relay.close();
        }
    }

    @BeforeEach
    void resetReservations() {
        jdbc.update("delete from product.multipart_upload_session");
        jdbc.update("insert into product.multipart_upload_quota (id) values (1) on conflict (id) do nothing");
    }

    static boolean largeFixtureEnabled() {
        return VERSIONED_LARGE || LARGE_PNG_PATH != null;
    }

    @Test
    @DisabledIf(value = "largeFixtureEnabled", disabledReason = "The large retention fixture uses different part and quota limits")
    void twoSignedPartsResumeAndCommittedScanApprovesAStillPrivateCopy() throws Exception {
        byte[] first = new byte[PART_BYTES];
        Arrays.fill(first, (byte) 0x21);
        byte[] last = {0x09, 0x10, 0x22, 0x31};
        int total = first.length + last.length;
        UUID idempotencyKey = UUID.randomUUID();

        var created = create(total, idempotencyKey);
        assertThat(created).hasStatus(HttpStatus.CREATED).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var session = data(created);
        String sessionPath = PATH + "/" + session.path("sessionId").asString();
        String key = "quarantine/" + session.path("sessionId").asString();
        assertThat(session.path("status").asString()).isEqualTo("UPLOADING");
        assertThat(session.path("partSize").asInt()).isEqualTo(PART_BYTES);
        assertThat(session.path("partCount").asInt()).isEqualTo(2);
        var replayCreate = create(total, idempotencyKey);
        assertThat(replayCreate).hasStatusOk();
        assertThat(data(replayCreate).path("sessionId").asString()).isEqualTo(session.path("sessionId").asString());
        assertThat(data(replayCreate).path("status").asString()).isEqualTo("UPLOADING");

        try (HttpClient http = httpClient(); S3Client storage = inspector()) {
            var empty = exchange(HttpMethod.GET, sessionPath + "/parts", null, OWNER, MemberRole.ADMIN);
            assertThat(empty).hasStatusOk();
            assertThat(data(empty).path("parts").isArray()).isTrue();
            assertThat(data(empty).path("parts").size()).isZero();
            String originalEtag = putPart(http, sessionPath, 1, first);
            var resumed = exchange(HttpMethod.GET, sessionPath + "/parts", null, OWNER, MemberRole.ADMIN);
            assertThat(resumed).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            var parts = data(resumed).path("parts");
            assertThat(parts.size()).isEqualTo(1);
            var uploaded = parts.path(0);
            assertThat(uploaded.size()).isEqualTo(4);
            assertThat(uploaded.path("partNumber").asInt()).isEqualTo(1);
            assertThat(uploaded.path("contentLength").asLong()).isEqualTo(first.length);
            String firstChecksum = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(first));
            assertThat(uploaded.path("checksumSha256").asString()).isEqualTo(firstChecksum);
            String firstEtag = uploaded.path("etag").asString();
            assertThat(firstEtag.replace("\"", "")).isEqualTo(originalEtag.replace("\"", ""));

            String lastEtag = putPart(http, sessionPath, 2, last);
            String completion = JSON.writeValueAsString(Map.of("parts", List.of(
                Map.of("partNumber", 2, "etag", lastEtag), Map.of("partNumber", 1, "etag", firstEtag))));
            var completed = exchange(HttpMethod.POST, sessionPath + "/complete", completion, OWNER, MemberRole.ADMIN);
            assertThat(completed).hasStatusOk();
            assertThat(data(completed).path("status").asString()).isEqualTo("UPLOADED");
            assertThat(data(completed).path("publicUrl").isMissingNode()).isTrue();
            var closedParts = exchange(HttpMethod.GET, sessionPath + "/parts", null, OWNER, MemberRole.ADMIN);
            assertThat(closedParts).hasStatus(HttpStatus.CONFLICT);
            assertThat(body(closedParts).at("/dataHeader/resultCode").asString()).isEqualTo("MULTIPART_UPLOAD_007");
            var replay = exchange(HttpMethod.POST, sessionPath + "/complete", completion, OWNER, MemberRole.ADMIN);
            assertThat(replay).hasStatusOk();
            assertThat(data(replay)).isEqualTo(data(completed));
            var events = scanEvents(session.path("sessionId").asString());
            assertThat(events).hasSize(1);
            var envelope = JSON.readTree(events.getFirst());
            assertThat(envelope.path("schemaVersion").asInt()).isEqualTo(1);
            assertThat(envelope.path("payload")).isEqualTo(JSON.valueToTree(Map.of(
                "sessionId", session.path("sessionId").asString(), "objectKey", key,
                "expectedContentType", "video/mp4", "expectedBytes", total)));
            var read = exchange(HttpMethod.GET, sessionPath, null, OWNER, MemberRole.ADMIN);
            assertThat(read).hasStatusOk();
            assertThat(data(read)).isEqualTo(data(completed));

            var assembled = storage.getObjectAsBytes(request -> request.bucket(BUCKET).key(key));
            assertThat(assembled.response().contentType()).isEqualTo("video/mp4");
            byte[] expected = Arrays.copyOf(first, total);
            System.arraycopy(last, 0, expected, first.length, last.length);
            assertThat(Arrays.equals(assembled.asByteArray(), expected)).isTrue();

            var anonymous = HttpRequest.newBuilder(URI.create(endpoint() + "/" + BUCKET + "/" + key)).timeout(IO_TIMEOUT).GET().build();
            assertThat(http.send(anonymous, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);

            confirmPrivateApproval(http, storage, sessionPath, completion, session.path("sessionId").asString(),
                envelope.path("eventId").asString(), expected);
        }
    }

    private void confirmPrivateApproval(HttpClient http, S3Client storage, String sessionPath, String completion, String sessionId,
                                        String eventId, byte[] expected) throws Exception {
        String approvedKey = "approved/v1/" + sessionId;
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(expected));
        assertThat(jdbc.queryForObject("select scan_request_event_id from product.multipart_upload_session where id = ?",
            UUID.class, UUID.fromString(sessionId))).isEqualTo(UUID.fromString(eventId));
        publishScanResults(sessionId, eventId, expected.length, sha256);

        await().atMost(Duration.ofSeconds(45)).untilAsserted(() -> {
            var ownerRead = exchange(HttpMethod.GET, sessionPath, null, OWNER, MemberRole.ADMIN);
            assertThat(ownerRead).hasStatusOk();
            assertThat(data(ownerRead).path("status").asString()).isEqualTo("UPLOADED");
            assertThat(data(ownerRead).path("scanStatus").asString()).isEqualTo("READY");
            assertThat(data(ownerRead).path("publicUrl").isMissingNode()).isTrue();
        });
        var approved = storage.getObjectAsBytes(request -> request.bucket(BUCKET).key(approvedKey));
        assertThat(approved.response().contentType()).isEqualTo("video/mp4");
        assertThat(approved.asByteArray()).containsExactly(expected);
        var anonymous = HttpRequest.newBuilder(URI.create(endpoint() + "/" + BUCKET + "/" + approvedKey)).timeout(IO_TIMEOUT).GET().build();
        assertThat(http.send(anonymous, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        assertThat(exchange(HttpMethod.GET, sessionPath, null, OWNER + 1, MemberRole.ADMIN)).hasStatus(HttpStatus.NOT_FOUND);
        var replay = exchange(HttpMethod.POST, sessionPath + "/complete", completion, OWNER, MemberRole.ADMIN);
        assertThat(replay).hasStatusOk();
        assertThat(data(replay).path("scanStatus").asString()).isEqualTo("READY");
        assertThat(scanEvents(sessionId)).hasSize(1);
        assertThat(jdbc.queryForObject("""
            select count(*) from product.processed_event where consumer_group = ? and event_id = ?
            """, Long.class, RESULT_TOPIC, UUID.fromString(eventId))).isEqualTo(1L);
    }

    private KafkaProducer<String, String> transactionalProducer(String sessionId) {
        return new KafkaProducer<>(Map.of(
            ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString(),
            ProducerConfig.TRANSACTIONAL_ID_CONFIG, "multipart-result-fixture-" + sessionId,
            ProducerConfig.MAX_BLOCK_MS_CONFIG, IO_TIMEOUT.toMillis()
        ), new StringSerializer(), new StringSerializer());
    }

    private void publishScanResults(String sessionId, String eventId, int bytes, String sha256) throws Exception {
        try (var producer = transactionalProducer(sessionId)) {
            producer.initTransactions();
            producer.beginTransaction();
            var aborted = JSON.writeValueAsString(Map.of("schemaVersion", 1, "policyVersion", 1, "decision", "REJECT",
                "reason", "detection", "sourceEventId", eventId, "sessionId", sessionId, "attempts", 1));
            producer.send(new ProducerRecord<>(RESULT_TOPIC, sessionId, aborted)).get(IO_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            producer.abortTransaction();

            producer.beginTransaction();
            var accepted = JSON.writeValueAsString(Map.of("schemaVersion", 1, "policyVersion", 1, "decision", "PASS",
                "reason", "clean", "sourceEventId", eventId, "sessionId", sessionId, "attempts", 1,
                "contentSha256", sha256, "bytes", bytes, "contentType", "video/mp4"));
            producer.send(new ProducerRecord<>(RESULT_TOPIC, sessionId, accepted)).get(IO_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            producer.commitTransaction();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = RUN_VERSIONED, matches = "1")
    void scansAndApprovesTheRecordedVersionAfterAnEqualSizeReplacement() throws Exception {
        try (HttpClient http = httpClient(); S3Client storage = inspector()) {
            UUID key = UUID.randomUUID();
            byte[] original = {2, 7, 1, 8, 2, 8};
            var refused = create(original.length, "image/png", key);
            assertThat(refused).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(body(refused).at("/dataHeader/resultCode").asString()).isEqualTo("MULTIPART_UPLOAD_013");
            assertThat(jdbc.queryForObject("select count(*) from product.multipart_upload_session", Long.class)).isZero();
            assertThat(sessionStore.ownerActiveBytes(OWNER)).isZero();
            assertThat(sessionStore.environmentReservedBytes()).isZero();
            assertThat(storage.listMultipartUploads(r -> r.bucket(BUCKET)).uploads()).isEmpty();

            storage.putBucketVersioning(r -> r.bucket(BUCKET).versioningConfiguration(config -> config.status("Enabled")));
            await().atMost(IO_TIMEOUT).untilAsserted(() -> assertThat(storage.getBucketVersioning(r -> r.bucket(BUCKET)).statusAsString())
                .isEqualTo("Enabled"));
            byte[] replacement = {1, 4, 1, 4, 2, 1};
            var created = create(original.length, "image/png", key);
            assertThat(created).hasStatus(HttpStatus.CREATED);
            String session = data(created).path("sessionId").asString();
            String sessionPath = PATH + "/" + session;
            String sourceKey = "quarantine/" + session;
            String etag = putPart(http, sessionPath, 1, original);
            String completion = JSON.writeValueAsString(Map.of("parts", List.of(Map.of("partNumber", 1, "etag", etag))));
            assertThat(exchange(HttpMethod.POST, sessionPath + "/complete", completion, OWNER, MemberRole.ADMIN)).hasStatusOk();
            String originalVersion = storage.headObject(r -> r.bucket(BUCKET).key(sourceKey)).versionId();
            assertThat(UUID.fromString(originalVersion).toString()).isEqualTo(originalVersion);

            var events = scanEvents(session);
            assertThat(events).hasSize(1);
            var event = JSON.readTree(events.getFirst());
            assertThat(event.path("schemaVersion").asInt()).isEqualTo(2);
            assertThat(event.path("payload").path("sourceVersionId").asString()).isEqualTo(originalVersion);
            String replacementVersion = storage.putObject(r -> r.bucket(BUCKET).key(sourceKey).contentType("image/png"),
                RequestBody.fromBytes(replacement)).versionId();
            assertThat(replacementVersion).isNotEqualTo(originalVersion);
            publishVersionedScanResults(session, event.path("eventId").asString(), replacementVersion, originalVersion, original);

            await().atMost(Duration.ofSeconds(90)).untilAsserted(() -> {
                var response = exchange(HttpMethod.GET, sessionPath, null, OWNER, MemberRole.ADMIN);
                assertThat(response).hasStatusOk();
                assertThat(data(response).path("scanStatus").asString()).isEqualTo("READY");
            });
            assertThat(storage.getObjectAsBytes(r -> r.bucket(BUCKET).key("approved/v1/" + session)).asByteArray())
                .containsExactly(original);
            assertThat(storage.getObjectAsBytes(r -> r.bucket(BUCKET).key(sourceKey)).asByteArray()).containsExactly(replacement);
        }
    }

    private void publishVersionedScanResults(String session, String sourceEventId, String wrongVersion,
        String originalVersion, byte[] bytes) throws Exception {
        var result = new HashMap<String, Object>(Map.of(
            "schemaVersion", 2, "policyVersion", 1, "sessionId", session, "sourceEventId", sourceEventId, "attempts", 1));
        try (var producer = transactionalProducer(session)) {
            producer.initTransactions();
            producer.beginTransaction();
            // 이 결과가 잘못 적용되면 이후 정당한 PASS보다 먼저 최종 REJECTED가 된다.
            result.putAll(Map.of("sourceVersionId", wrongVersion, "decision", "REJECT", "reason", "detection"));
            producer.send(new ProducerRecord<>(RESULT_TOPIC, session, JSON.writeValueAsString(result)))
                .get(IO_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            result.putAll(Map.of("sourceVersionId", originalVersion, "decision", "PASS", "reason", "clean",
                "bytes", bytes.length, "contentType", "image/png",
                "contentSha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))));
            producer.send(new ProducerRecord<>(RESULT_TOPIC, session, JSON.writeValueAsString(result)))
                .get(IO_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            producer.commitTransaction();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = RUN_LIFECYCLE, matches = "1")
    void taggedLifecycleExpiryReleasesQuotaAndLeavesProtectedObjects() throws Exception {
        try (HttpClient http = httpClient(); S3Client storage = inspector()) {
            var approved = uploadApprovedFixture(http);
            byte[] rejectedBytes = {1, 2, 3, 4};
            var rejected = finishFixture(http, new ByteArrayInputStream(rejectedBytes), rejectedBytes.length, "image/png", "REJECTED");
            var replaced = finishFixture(http, new ByteArrayInputStream(rejectedBytes), rejectedBytes.length, "image/png", "REJECTED");
            assertThat(List.of(approved.sourceKey(), rejected.sourceKey(), replaced.sourceKey())).doesNotHaveDuplicates();
            assertThat(markFixtureIfDueAndUnchanged(storage, approved)).isFalse();
            assertThat(markFixtureIfDueAndUnchanged(storage, rejected)).isFalse();
            ageScanResult(rejected, 243);
            ageScanResult(approved, 242);
            ageScanResult(replaced, 241);
            String untaggedKey = "quarantine/control-" + UUID.randomUUID();
            storage.putObject(r -> r.bucket(BUCKET).key(untaggedKey), RequestBody.fromBytes(rejectedBytes));
            // 격리된 테스트 MinIO의 단독 작성자가 태그 부여 전에 교체를 재현한다.
            storage.putObject(r -> r.bucket(BUCKET).key(replaced.sourceKey()).contentType("image/png"),
                RequestBody.fromBytes(new byte[]{4, 3, 2, 1}));
            assertThat(markFixtureIfDueAndUnchanged(storage, replaced)).isFalse();
            assertThat(storage.getObjectTagging(r -> r.bucket(BUCKET).key(replaced.sourceKey())).tagSet()).isEmpty();
            assertThat(markFixtureIfDueAndUnchanged(storage, approved)).isTrue();
            assertThat(markFixtureIfDueAndUnchanged(storage, rejected)).isTrue();
            tagFixture(storage, approved.approvedKey());

            long originalBytes = (long) approved.bytes() + rejected.bytes() + replaced.bytes();
            int nextReservation = RETENTION_CAPACITY_BYTES - approved.bytes() - replaced.bytes();
            assertThat(sessionStore.ownerActiveBytes(OWNER)).isZero();
            assertThat(sessionStore.environmentReservedBytes()).isEqualTo(originalBytes);
            assertQuotaConflict(nextReservation);

            installFixtureExpiry(storage);
            try {
                await().atMost(Duration.ofMinutes(4)).pollInterval(Duration.ofSeconds(2)).untilAsserted(() -> {
                    assertFixtureAbsent(storage, approved.sourceKey());
                    assertFixtureAbsent(storage, rejected.sourceKey());
                    assertFixtureTagsAbsent(storage, approved.sourceKey());
                    assertFixtureTagsAbsent(storage, rejected.sourceKey());
                });
                assertProtectedFixtures(storage, approved, replaced, untaggedKey, rejectedBytes);

                // 만료 규칙이 활성인 상태에서 스케줄러의 정산 유스케이스를 실행한다.
                retention.releaseDueQuarantine();
                retention.releaseDueQuarantine();
                retention.releaseDueQuarantine();
                var approvedSession = sessionStore.find(approved.id(), OWNER).orElseThrow();
                var rejectedSession = sessionStore.find(rejected.id(), OWNER).orElseThrow();
                var replacedSession = sessionStore.find(replaced.id(), OWNER).orElseThrow();
                assertThat(approvedSession.getQuarantineReleasedAt()).isNotNull();
                assertThat(approvedSession.getLeaseToken()).isNull();
                assertThat(rejectedSession.getQuarantineReleasedAt()).isNotNull();
                assertThat(rejectedSession.getLeaseToken()).isNull();
                assertThat(replacedSession.getQuarantineReleasedAt()).isNull();
                assertThat(replacedSession.getLeaseToken()).isNotNull();
                assertThat(sessionStore.ownerActiveBytes(OWNER)).isZero();
                assertThat(sessionStore.environmentReservedBytes()).isEqualTo((long) approved.bytes() + replaced.bytes());
                assertProtectedFixtures(storage, approved, replaced, untaggedKey, rejectedBytes);
                assertQuotaConflict(nextReservation + 1);
                assertThat(create(nextReservation, UUID.randomUUID())).hasStatus(HttpStatus.CREATED);
            } finally {
                storage.deleteBucketLifecycle(r -> r.bucket(BUCKET));
            }
            assertThatThrownBy(() -> storage.getBucketLifecycleConfiguration(r -> r.bucket(BUCKET)))
                .isInstanceOf(S3Exception.class)
                .satisfies(error -> assertThat(((S3Exception) error).awsErrorDetails().errorCode())
                    .isEqualTo("NoSuchLifecycleConfiguration"));
            assertFixtureAbsent(storage, approved.sourceKey());
            assertFixtureAbsent(storage, rejected.sourceKey());
        }
    }

    private void assertQuotaConflict(int bytes) {
        var response = create(bytes, UUID.randomUUID());
        assertThat(response).hasStatus(HttpStatus.CONFLICT);
        assertThat(body(response).at("/dataHeader/resultCode").asString()).isEqualTo("MULTIPART_UPLOAD_005");
    }

    private static void assertProtectedFixtures(S3Client storage, CompletedFixture approved, CompletedFixture replaced,
                                                 String untaggedKey, byte[] untaggedBytes) {
        assertThat(storage.headObject(r -> r.bucket(BUCKET).key(approved.approvedKey())).contentLength())
            .isEqualTo(approved.bytes());
        assertThat(storage.getObjectTagging(r -> r.bucket(BUCKET).key(approved.approvedKey())).tagSet())
            .containsExactly(ELIGIBLE);
        assertThat(storage.getObjectAsBytes(r -> r.bucket(BUCKET).key(replaced.sourceKey())).asByteArray())
            .containsExactly(new byte[]{4, 3, 2, 1});
        assertThat(storage.getObjectAsBytes(r -> r.bucket(BUCKET).key(untaggedKey)).asByteArray())
            .containsExactly(untaggedBytes);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = RUN_VERSIONED_LARGE, matches = "1")
    void sameAdminCanCompleteVersionedImageAndVideoAboveTheActiveOwnerLimit() throws Exception {
        try (HttpClient http = httpClient(); S3Client storage = inspector()) {
            storage.putBucketVersioning(r -> r.bucket(BUCKET).versioningConfiguration(config -> config.status("Enabled")));
            await().atMost(IO_TIMEOUT).untilAsserted(() -> assertThat(storage.getBucketVersioning(r -> r.bucket(BUCKET)).statusAsString())
                .isEqualTo("Enabled"));

            var image = uploadVersionedFixture(http, 800, "image/png");
            assertVersionedApproval(storage, image);
            assertThat(sessionStore.ownerActiveBytes(OWNER)).isZero();
            assertThat(sessionStore.environmentReservedBytes()).isEqualTo(LARGE_PNG_BYTES);

            var video = uploadVersionedFixture(http, 1024, "video/mp4");
            assertVersionedApproval(storage, video);
            assertThat(sessionStore.ownerActiveBytes(OWNER)).isZero();
            assertThat(sessionStore.environmentReservedBytes()).isEqualTo((long) LARGE_PNG_BYTES + LARGE_MP4_BYTES);
            assertQuotaConflict(1);
        }
    }

    private CompletedFixture uploadVersionedFixture(HttpClient http, int mebibytes, String contentType) throws Exception {
        byte[] block = new byte[MIB];
        var inputBlocks = IntStream.range(0, mebibytes).mapToObj(ignored -> new ByteArrayInputStream(block)).toList();
        try (var input = new SequenceInputStream(Collections.enumeration(inputBlocks))) {
            return finishFixture(http, input, mebibytes * MIB, contentType, "READY");
        }
    }

    private void assertVersionedApproval(S3Client storage, CompletedFixture fixture) {
        var session = sessionStore.find(fixture.id(), OWNER).orElseThrow();
        assertThat(session.getSourceVersionId()).isNotNull();
        assertThat(session.getApprovedVersionId()).isNotBlank();
        var source = storage.headObject(r -> r.bucket(BUCKET).key(session.objectKey()).versionId(session.getSourceVersionId().toString()));
        var approved = storage.headObject(r -> r.bucket(BUCKET).key(session.approvedObjectKey()).versionId(session.getApprovedVersionId()));
        assertThat(source.contentLength()).isEqualTo(fixture.bytes());
        assertThat(approved.contentLength()).isEqualTo(fixture.bytes());
        assertThat(approved.versionId()).isEqualTo(session.getApprovedVersionId());
    }

    private CompletedFixture uploadApprovedFixture(HttpClient http) throws Exception {
        if (LARGE_PNG_PATH == null) {
            byte[] bytes = {2, 7, 1, 8, 2, 8};
            return finishFixture(http, new ByteArrayInputStream(bytes), bytes.length, "image/png", "READY");
        }
        Path path = Path.of(LARGE_PNG_PATH);
        assertThat(Files.size(path)).isEqualTo(LARGE_PNG_BYTES);
        try (InputStream bytes = Files.newInputStream(path)) {
            return finishFixture(http, bytes, LARGE_PNG_BYTES, "image/png", "READY");
        }
    }

    private CompletedFixture finishFixture(HttpClient http, InputStream input, int bytes, String contentType, String status) throws Exception {
        var created = create(bytes, contentType, UUID.randomUUID());
        assertThat(created).hasStatus(HttpStatus.CREATED);
        UUID id = UUID.fromString(data(created).path("sessionId").asString());
        String sessionPath = PATH + "/" + id;
        var parts = new ArrayList<Map<String, Object>>();
        var digest = MessageDigest.getInstance("SHA-256");
        int partBytes = VERSIONED_LARGE ? LARGE_PART_BYTES : RETENTION_PART_BYTES;
        assertThat(data(created).path("partCount").asInt()).isEqualTo(Math.ceilDiv(bytes, partBytes));
        int remaining = bytes;
        while (remaining > 0) {
            int count = Math.min(remaining, partBytes);
            byte[] part = input.readNBytes(count);
            assertThat(part).hasSize(count);
            digest.update(part);
            int number = parts.size() + 1;
            parts.add(Map.of("partNumber", number, "etag", putPart(http, sessionPath, number, part)));
            remaining -= count;
        }
        assertThat(input.read()).isEqualTo(-1);
        assertThat(exchange(HttpMethod.POST, sessionPath + "/complete", JSON.writeValueAsString(Map.of("parts", parts)),
            OWNER, MemberRole.ADMIN)).hasStatusOk();
        var event = JSON.readTree(scanEvents(id.toString()).getFirst());
        String eventId = event.path("eventId").asString();
        int schemaVersion = event.path("schemaVersion").asInt();
        if (VERSIONED_LARGE) {
            assertThat(schemaVersion).isEqualTo(2);
        }
        boolean accepted = "READY".equals(status);
        var result = new HashMap<String, Object>(Map.of(
            "schemaVersion", schemaVersion, "policyVersion", 1, "sessionId", id, "sourceEventId", eventId, "attempts", 1,
            "decision", accepted ? "PASS" : "REJECT", "reason", accepted ? "clean" : "detection"));
        if (schemaVersion == 2) {
            String sourceVersion = event.path("payload").path("sourceVersionId").asString();
            assertThat(sourceVersion).isNotBlank();
            result.put("sourceVersionId", sourceVersion);
        }
        if (accepted) {
            result.putAll(Map.of("bytes", bytes, "contentType", contentType, "contentSha256", HexFormat.of().formatHex(digest.digest())));
        }
        try (var producer = transactionalProducer(id.toString())) {
            producer.initTransactions();
            producer.beginTransaction();
            producer.send(new ProducerRecord<>(RESULT_TOPIC, id.toString(), JSON.writeValueAsString(result)))
                .get(IO_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            producer.commitTransaction();
        }
        await().atMost(Duration.ofSeconds(140)).untilAsserted(() -> {
            var read = exchange(HttpMethod.GET, sessionPath, null, OWNER, MemberRole.ADMIN);
            assertThat(read).hasStatusOk();
            assertThat(data(read).path("scanStatus").asString()).isEqualTo(status);
        });
        try (S3Client storage = inspector()) {
            return new CompletedFixture(id, bytes, storage.headObject(r -> r.bucket(BUCKET).key("quarantine/" + id)).eTag());
        }
    }

    private void ageScanResult(CompletedFixture fixture, int hours) {
        int updated = jdbc.update("""
            update product.multipart_upload_session set scan_finalized_at = current_timestamp - (? * interval '1 hour')
            where id = ? and scan_finalized_at is not null
            """, hours, fixture.id());
        assertThat(updated).isEqualTo(1);
    }

    private boolean markFixtureIfDueAndUnchanged(S3Client storage, CompletedFixture fixture) {
        Instant now = Instant.now();
        var session = sessionStore.find(fixture.id(), OWNER).orElseThrow();
        if (!session.quarantineReleaseDue(now.minus(retentionProperties.ready()), now.minus(retentionProperties.rejected()), now)) {
            return false;
        }
        // 버전 미설정 버킷의 HEAD→태깅은 원자적이지 않다. 단독 작성자인 테스트 안에서만 쓴다.
        String current = storage.headObject(r -> r.bucket(BUCKET).key(fixture.sourceKey())).eTag();
        if (!fixture.sourceEtag().equals(current)
            || !storage.getObjectTagging(r -> r.bucket(BUCKET).key(fixture.sourceKey())).tagSet().isEmpty()) {
            return false;
        }
        tagFixture(storage, fixture.sourceKey());
        return true;
    }

    private static void tagFixture(S3Client storage, String key) {
        storage.putObjectTagging(r -> r.bucket(BUCKET).key(key).tagging(tagging -> tagging.tagSet(ELIGIBLE)));
    }

    private static void installFixtureExpiry(S3Client storage) {
        Instant pastMidnight = Instant.now().truncatedTo(ChronoUnit.DAYS).minus(1, ChronoUnit.DAYS);
        var rule = LifecycleRule.builder().id("fixture-retention").status(ExpirationStatus.ENABLED)
            .filter(filter -> filter.and(selector -> selector.prefix("quarantine/").tags(ELIGIBLE)))
            .expiration(expiration -> expiration.date(pastMidnight)).build();
        storage.putBucketLifecycleConfiguration(r -> r.bucket(BUCKET).lifecycleConfiguration(config -> config.rules(rule)));
    }

    private static void assertFixtureAbsent(S3Client storage, String key) {
        assertThatThrownBy(() -> storage.headObject(r -> r.bucket(BUCKET).key(key)))
            .isInstanceOf(S3Exception.class)
            .satisfies(error -> assertThat(((S3Exception) error).statusCode()).isEqualTo(404));
    }

    private static void assertFixtureTagsAbsent(S3Client storage, String key) {
        assertThatThrownBy(() -> storage.getObjectTagging(r -> r.bucket(BUCKET).key(key)))
            .isInstanceOf(S3Exception.class)
            .satisfies(error -> {
                var storageError = (S3Exception) error;
                assertThat(storageError.statusCode()).isEqualTo(404);
                assertThat(storageError.awsErrorDetails().errorCode()).isEqualTo("NoSuchKey");
            });
    }

    private record CompletedFixture(UUID id, int bytes, String sourceEtag) {
        String sourceKey() {
            return "quarantine/" + id;
        }

        String approvedKey() {
            return "approved/v1/" + id;
        }
    }

    @Test
    @DisabledIf(value = "largeFixtureEnabled", disabledReason = "The large retention fixture uses different part and quota limits")
    void outboxInsertFailureRollsBackUploadedStateAndKeepsLeaseForRetry() {
        var created = create(32, UUID.randomUUID());
        assertThat(created).hasStatus(HttpStatus.CREATED);
        UUID sessionId = UUID.fromString(data(created).path("sessionId").asString());
        var claimed = sessions.claimCompletion(OWNER, sessionId);
        UUID token = claimed.getLeaseToken();
        sessions.beforeCompletion(sessionId, token);
        jdbc.execute("""
            alter table product.outbox add constraint multipart_test_reject_scan
            check (event_type <> 'multipart-upload-scan-requested') not valid
            """);
        try {
            assertThatThrownBy(() -> sessions.uploaded(sessionId, token))
                .hasStackTraceContaining("multipart_test_reject_scan");
            assertThat(jdbc.queryForObject("select status from product.multipart_upload_session where id = ?", String.class, sessionId))
                .isEqualTo("COMPLETING");
            assertThat(jdbc.queryForObject("select scan_request_event_id from product.multipart_upload_session where id = ?", UUID.class, sessionId))
                .isNull();
            assertThat(scanEvents(sessionId.toString())).isEmpty();
        } finally {
            jdbc.execute("alter table product.outbox drop constraint multipart_test_reject_scan");
        }

        sessions.uploaded(sessionId, token);
        assertThat(scanEvents(sessionId.toString())).hasSize(1);
    }

    private List<String> scanEvents(String sessionId) {
        return jdbc.queryForList("""
            select payload from product.outbox where aggregate_id = ? and event_type = 'multipart-upload-scan-requested'
            """, String.class, sessionId);
    }

    @Test
    @DisabledIf(value = "largeFixtureEnabled", disabledReason = "The large retention fixture uses different part and quota limits")
    void permissionsAndOwnershipAreCheckedByTheAdminApi() {
        var unauthenticated = mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(createPayload(32))
            .header("Idempotency-Key", UUID.randomUUID()).exchange();
        assertThat(unauthenticated).hasStatus(HttpStatus.UNAUTHORIZED);
        var forbidden = mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(createPayload(32))
            .header("Idempotency-Key", UUID.randomUUID())
            .header(HttpHeaders.AUTHORIZATION, bearer(OWNER, MemberRole.MANAGER)).exchange();
        assertThat(forbidden).hasStatus(HttpStatus.FORBIDDEN);

        var created = create(32, UUID.randomUUID());
        assertThat(created).hasStatus(HttpStatus.CREATED);
        String sessionPath = PATH + "/" + data(created).path("sessionId").asString();
        long differentOwner = OWNER + 1;
        var otherAdmin = exchange(HttpMethod.GET, sessionPath, null, differentOwner, MemberRole.ADMIN);
        assertThat(otherAdmin).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(body(otherAdmin).at("/dataHeader/resultCode").asString()).isEqualTo("MULTIPART_UPLOAD_002");
        var otherAdminParts = exchange(HttpMethod.GET, sessionPath + "/parts", null, differentOwner, MemberRole.ADMIN);
        assertThat(otherAdminParts).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(body(otherAdminParts).at("/dataHeader/resultCode").asString()).isEqualTo("MULTIPART_UPLOAD_002");

        String checksum = Base64.getEncoder().encodeToString(new byte[32]);
        String partPayload = JSON.writeValueAsString(Map.of("checksumSha256", checksum));
        assertThat(exchange(HttpMethod.POST, sessionPath + "/parts/1", partPayload, differentOwner, MemberRole.ADMIN))
            .hasStatus(HttpStatus.NOT_FOUND);
        String completePayload = JSON.writeValueAsString(Map.of("parts", List.of(Map.of("partNumber", 1, "etag", "fixture"))));
        assertThat(exchange(HttpMethod.POST, sessionPath + "/complete", completePayload, differentOwner, MemberRole.ADMIN))
            .hasStatus(HttpStatus.NOT_FOUND);
        assertThat(exchange(HttpMethod.DELETE, sessionPath, null, differentOwner, MemberRole.ADMIN)).hasStatus(HttpStatus.NOT_FOUND);

        assertThat(exchange(HttpMethod.GET, sessionPath, null, OWNER, MemberRole.ADMIN)).hasStatusOk();
        assertThat(exchange(HttpMethod.DELETE, sessionPath, null, OWNER, MemberRole.ADMIN)).hasStatusOk();
    }

    @Test
    @DisabledIf(value = "largeFixtureEnabled", disabledReason = "The large retention fixture uses different part and quota limits")
    void cancellationAbortsUploadedPartsAndAllowsTheSameCapacityToBeReservedAgain() throws Exception {
        var created = create(CAPACITY_BYTES, UUID.randomUUID());
        assertThat(created).hasStatus(HttpStatus.CREATED);
        String sessionId = data(created).path("sessionId").asString();
        String sessionPath = PATH + "/" + sessionId;
        String key = "quarantine/" + sessionId;

        try (HttpClient http = httpClient(); S3Client storage = inspector()) {
            putPart(http, sessionPath, 1, new byte[PART_BYTES]);
            var pending = storage.listMultipartUploads(request -> request.bucket(BUCKET).prefix(key)).uploads();
            assertThat(pending).extracting(MultipartUpload::key).containsExactly(key);
            var unavailable = create(CAPACITY_BYTES, UUID.randomUUID());
            assertThat(unavailable).hasStatus(HttpStatus.CONFLICT);
            assertThat(body(unavailable).at("/dataHeader/resultCode").asString()).isEqualTo("MULTIPART_UPLOAD_005");

            var canceled = exchange(HttpMethod.DELETE, sessionPath, null, OWNER, MemberRole.ADMIN);
            assertThat(canceled).hasStatusOk();
            assertThat(data(canceled).path("status").asString()).isEqualTo("CANCELED");
            assertThat(storage.listMultipartUploads(request -> request.bucket(BUCKET).prefix(key)).uploads()).isEmpty();
            var replayCancel = exchange(HttpMethod.DELETE, sessionPath, null, OWNER, MemberRole.ADMIN);
            assertThat(replayCancel).hasStatusOk();
            assertThat(data(replayCancel)).isEqualTo(data(canceled));
            var replacement = create(CAPACITY_BYTES, UUID.randomUUID());
            assertThat(replacement).hasStatus(HttpStatus.CREATED);
            String replacementPath = PATH + "/" + data(replacement).path("sessionId").asString();
            assertThat(exchange(HttpMethod.DELETE, replacementPath, null, OWNER, MemberRole.ADMIN)).hasStatusOk();
        }
    }

    private MvcTestResult create(int contentLength, UUID idempotencyKey) {
        return create(contentLength, "video/mp4", idempotencyKey);
    }

    private MvcTestResult create(int contentLength, String contentType, UUID idempotencyKey) {
        return mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON)
            .content(JSON.writeValueAsString(Map.of("contentType", contentType, "contentLength", contentLength)))
            .header("Idempotency-Key", idempotencyKey)
            .header(HttpHeaders.AUTHORIZATION, bearer(OWNER, MemberRole.ADMIN)).exchange();
    }

    private static String createPayload(int contentLength) {
        return JSON.writeValueAsString(Map.of("contentType", "video/mp4", "contentLength", contentLength));
    }

    private MvcTestResult exchange(HttpMethod method, String uri, String payload, long actor, MemberRole role) {
        var request = mvc.method(method).uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(actor, role));
        if (payload != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(payload);
        }
        return request.exchange();
    }

    private String putPart(HttpClient http, String sessionPath, int number, byte[] bytes) throws Exception {
        String sha256 = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
        var response = exchange(HttpMethod.POST, sessionPath + "/parts/" + number,
            JSON.writeValueAsString(Map.of("checksumSha256", sha256)), OWNER, MemberRole.ADMIN);
        assertThat(response).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var ticket = data(response);
        assertThat(ticket.path("method").asString()).isEqualTo("PUT");
        assertThat(ticket.path("contentLength").asInt()).isEqualTo(bytes.length);
        assertThat(ticket.path("headers").path("x-amz-checksum-sha256").asString()).isEqualTo(sha256);
        var put = HttpRequest.newBuilder(URI.create(ticket.path("uploadUrl").asString())).timeout(IO_TIMEOUT)
            .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes));
        ticket.path("headers").properties().forEach(header -> put.header(header.getKey(), header.getValue().asString()));
        var uploaded = http.send(put.build(), HttpResponse.BodyHandlers.discarding());
        assertThat(uploaded.statusCode()).isEqualTo(200);
        return uploaded.headers().firstValue("ETag").orElseThrow();
    }

    private static HttpClient httpClient() {
        return HttpClient.newBuilder().connectTimeout(IO_TIMEOUT).build();
    }

    private static String bearer(long actor, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(actor, role).tokenValue();
    }

    private static JsonNode body(MvcTestResult result) {
        return JSON.readTree(result.getResponse().getContentAsByteArray());
    }

    private static JsonNode data(MvcTestResult result) {
        return body(result).path("dataBody");
    }

    private static S3Client inspector() {
        return S3Client.builder().endpointOverride(URI.create(endpoint())).region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS, SECRET))).forcePathStyle(true)
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
            .overrideConfiguration(configuration -> configuration.apiCallTimeout(IO_TIMEOUT)).build();
    }

    private static synchronized String endpoint() {
        if (relay == null) {
            try {
                relay = new LoopbackTcpRelay(MINIO.getHost(), MINIO.getMappedPort(MINIO_PORT));
            } catch (IOException exception) {
                throw new UncheckedIOException("MinIO 테스트용 루프백 중계를 시작하지 못했습니다.", exception);
            }
        }
        return relay.endpoint();
    }
}
