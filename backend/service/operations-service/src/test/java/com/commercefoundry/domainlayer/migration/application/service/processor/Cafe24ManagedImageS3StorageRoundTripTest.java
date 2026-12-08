package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24ManagedImageS3StorageAdapter;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.RawResponse;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.ValidatedImage;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageStageProcessor.Reason;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageStageProcessor.Rejected;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

@Timeout(25)
class Cafe24ManagedImageS3StorageRoundTripTest {

    private static final String BUCKET = "d5-fixture";
    private static final URI MEDIA_BASE = URI.create("https://media.example.test");
    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private static final String CONTENT_TYPE = "image/png";
    private static final String ETAG = "\"opaque-1\"";
    private static final String CHANGED_ETAG = "\"opaque-2\"";
    private static final String KEY = "products/migrated/02a3e298f1533f62558c58e4c70edcab9af5a50d62d925fd5390942020fb0fb8.png";

    private S3Fixture server;
    private S3Client client;
    private Cafe24ManagedImageS3StorageAdapter adapter;
    private Cafe24ManagedImageStageProcessor stage;

    @BeforeEach
    void start() throws IOException {
        server = new S3Fixture();
        client = S3Client.builder().endpointOverride(server.endpoint()).region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("synthetic-access", "synthetic-secret")))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).expectContinueEnabled(false)
                .chunkedEncodingEnabled(false).build())
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
            .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofSeconds(2)).socketTimeout(Duration.ofSeconds(5)))
            .overrideConfiguration(config -> config.apiCallTimeout(Duration.ofSeconds(9)).retryStrategy(retry -> retry.maxAttempts(1)))
            .build();
        adapter = new Cafe24ManagedImageS3StorageAdapter(client, BUCKET);
        stage = new Cafe24ManagedImageStageProcessor(adapter, MEDIA_BASE);
    }

    @AfterEach
    void close() {
        try {
            if (client != null) {
                client.close();
            }
        } finally {
            if (server != null) {
                server.close();
            }
        }
    }

    @Test
    void concurrentStagesSendOnlyConditionalWritesAndShareTheConfirmedObject() throws Exception {
        server.missingProbes = new CountDownLatch(2);
        var image = image();

        try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = callers.submit(() -> stage.stage(image));
            var second = callers.submit(() -> stage.stage(image));

            assertThat(first.get(12, TimeUnit.SECONDS).publicUrl()).isEqualTo(MEDIA_BASE + "/" + KEY);
            assertThat(second.get(12, TimeUnit.SECONDS).publicUrl()).isEqualTo(MEDIA_BASE + "/" + KEY);
        }

        assertThat(server.created.get()).isOne();
        assertThat(server.preconditionFailures.get()).isOne();
        assertThat(server.object.get().bytes()).containsExactly(PNG);
        assertThat(server.requests).allSatisfy(request -> assertThat(request.path()).isEqualTo("/" + BUCKET + "/" + KEY));
        assertThat(server.requests.stream().filter(request -> request.method().equals("PUT")).toList())
            .hasSize(2).allSatisfy(request -> {
                assertThat(request.ifNoneMatch()).isEqualTo("*");
                assertThat(request.contentType()).isEqualTo(CONTENT_TYPE);
                assertThat(request.contentLength()).isEqualTo(Integer.toString(PNG.length));
                assertThat(request.grantsAcl()).isFalse();
            });
        assertThat(server.requests.stream().filter(request -> request.method().equals("GET") && request.range() == null).toList())
            .hasSize(2).allSatisfy(request -> assertThat(request.ifMatch()).isEqualTo(ETAG));
    }

    @Test
    void successfulCreationWithFailedConfirmationReturnsNoUrlAndRetryReusesTheObject() throws IOException {
        server.readFault.set(ReadFault.UNAVAILABLE);

        assertUnconfirmed();
        assertThat(server.created.get()).isOne();

        assertThat(stage.stage(image()).publicUrl()).isEqualTo(MEDIA_BASE + "/" + KEY);
        assertThat(server.puts.get()).isOne();
    }

    @ParameterizedTest
    @EnumSource(value = ReadFault.class, names = {"PRECONDITION_FAILED", "WRONG_RESPONSE_ETAG", "WRONG_RESPONSE_MIME",
        "DUPLICATE_RESPONSE_ETAG", "REPLACED_AFTER_READ", "PARTIAL", "TOO_LARGE"})
    void changedOrIncompleteReadReturnsNoUrl(ReadFault fault) throws IOException {
        server.object.set(new Stored(PNG, ETAG));
        server.readFault.set(fault);

        assertUnconfirmed();

        assertThat(server.puts.get()).isZero();
        assertThat(server.requests.stream().filter(request -> request.method().equals("GET")).toList())
            .singleElement().satisfies(request -> assertThat(request.ifMatch()).isEqualTo(ETAG));
        if (fault == ReadFault.REPLACED_AFTER_READ) {
            assertThat(server.requests.stream().map(ObservedRequest::method).toList()).containsExactly("HEAD", "GET", "HEAD");
        }
    }

    @Test
    void duplicateHeadEtagsAreRejectedBeforeAConditionalRead() throws IOException {
        server.object.set(new Stored(PNG, ETAG));
        server.duplicateHeadETag = true;

        assertUnconfirmed();

        assertThat(server.requests.stream().map(ObservedRequest::method).toList()).containsExactly("HEAD");
    }

    @ParameterizedTest
    @EnumSource(MissingFault.class)
    void deniedOrUnconfirmedAbsenceNeverAllowsCreate(MissingFault fault) throws IOException {
        server.missingFault = fault;

        assertUnconfirmed();

        assertThat(server.puts.get()).isZero();
    }

    @Test
    void objectAppearingBetweenHeadAndProbeIsConfirmedWithoutAWrite() throws IOException {
        server.appearOnProbe = true;

        assertThat(stage.stage(image()).publicUrl()).isEqualTo(MEDIA_BASE + "/" + KEY);

        assertThat(server.puts.get()).isZero();
        assertThat(server.requests.stream().map(ObservedRequest::method).toList()).containsExactly("HEAD", "GET", "HEAD", "GET", "HEAD");
    }

    @ParameterizedTest
    @EnumSource(PutFault.class)
    void ambiguousConditionalWriteStopsTheAttemptWithoutFallback(PutFault fault) throws IOException {
        server.putFault.set(fault);

        assertUnconfirmed();
        assertThat(server.puts.get()).isOne();
        assertThat(server.created.get()).isZero();
        assertThat(server.requests.stream().map(ObservedRequest::method).toList()).containsExactly("HEAD", "GET", "PUT");

        assertThat(stage.stage(image()).publicUrl()).isEqualTo(MEDIA_BASE + "/" + KEY);
        assertThat(server.puts.get()).isEqualTo(2);
    }

    @Test
    void keysOutsideD5AndUnpinnedReadsNeverReachStorage() {
        String outside = KEY.replace("products/migrated/", "products/original/");
        assertThatIllegalArgumentException().isThrownBy(() -> adapter.head(outside));
        assertThatIllegalArgumentException().isThrownBy(() -> adapter.putIfAbsent(outside, PNG, CONTENT_TYPE));
        assertThatIllegalArgumentException().isThrownBy(() -> adapter.read(outside, PNG.length, ETAG));
        assertThatIllegalArgumentException().isThrownBy(() -> adapter.read(KEY, PNG.length, "*"));
        assertThatIllegalArgumentException().isThrownBy(() -> adapter.read(KEY, PNG.length, "W/" + ETAG));
        assertThat(server.requests).isEmpty();
    }

    private void assertUnconfirmed() throws IOException {
        var image = image();
        assertThatThrownBy(() -> stage.stage(image)).isInstanceOfSatisfying(Rejected.class, failure -> {
            assertThat(failure.reason()).isEqualTo(Reason.STORAGE_UNCONFIRMED);
            assertThat(failure.getMessage()).isEqualTo(Reason.STORAGE_UNCONFIRMED.name());
            assertThat(failure.getCause()).isNull();
        });
    }

    private static ValidatedImage image() throws IOException {
        String host = "catalog-image.example.test";
        String source = "https://" + host + "/fixture";
        var validator = new Cafe24ManagedImageFetchValidator(Set.of(host), Set.of(source),
            ignored -> List.of(InetAddress.getByAddress(HexFormat.of().parseHex("97582c0b"))),
            request -> new RawResponse(200, (long) PNG.length, CONTENT_TYPE, new ByteArrayInputStream(PNG)));
        return validator.fetch(source);
    }

    private enum ReadFault {
        UNAVAILABLE, PRECONDITION_FAILED, WRONG_RESPONSE_ETAG, WRONG_RESPONSE_MIME, DUPLICATE_RESPONSE_ETAG, REPLACED_AFTER_READ, PARTIAL, TOO_LARGE
    }

    private enum MissingFault {
        HEAD_DENIED, PROBE_DENIED, BUCKET_MISSING, UNKNOWN_NOT_FOUND
    }

    private enum PutFault {
        CONFLICT, OTHER_PRECONDITION_FAILURE
    }

    private record Stored(byte[] bytes, String eTag) {
    }

    private record ObservedRequest(String method, String path, String ifNoneMatch, String ifMatch, String range,
                                   String contentType, String contentLength, boolean grantsAcl) {

        private static ObservedRequest capture(HttpExchange exchange) {
            var headers = exchange.getRequestHeaders();
            return new ObservedRequest(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(),
                headers.getFirst("If-None-Match"), headers.getFirst("If-Match"), headers.getFirst("Range"), headers.getFirst("Content-Type"),
                headers.getFirst("Content-Length"),
                headers.keySet().stream().map(header -> header.toLowerCase(Locale.ROOT))
                    .anyMatch(header -> header.equals("x-amz-acl") || header.startsWith("x-amz-grant-")));
        }
    }

    private static class S3Fixture implements AutoCloseable {

        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private final HttpServer http;
        private final ConcurrentLinkedQueue<ObservedRequest> requests = new ConcurrentLinkedQueue<>();
        private final AtomicReference<Stored> object = new AtomicReference<>();
        private final AtomicReference<ReadFault> readFault = new AtomicReference<>();
        private final AtomicReference<PutFault> putFault = new AtomicReference<>();
        private final AtomicInteger puts = new AtomicInteger();
        private final AtomicInteger created = new AtomicInteger();
        private final AtomicInteger preconditionFailures = new AtomicInteger();
        private volatile CountDownLatch missingProbes = new CountDownLatch(0);
        private volatile MissingFault missingFault;
        private volatile boolean appearOnProbe;
        private volatile boolean duplicateHeadETag;

        S3Fixture() throws IOException {
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            http.setExecutor(executor);
            http.createContext("/", this::handle);
            http.start();
        }

        URI endpoint() {
            return URI.create("http://127.0.0.1:" + http.getAddress().getPort());
        }

        private void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                var request = ObservedRequest.capture(exchange);
                requests.add(request);
                if (!request.path().equals("/" + BUCKET + "/" + KEY)) {
                    error(exchange, 400, "InvalidRequest");
                    return;
                }
                switch (request.method()) {
                    case "HEAD" -> head(exchange);
                    case "GET" -> {
                        if (request.range() == null) {
                            read(exchange, request);
                        } else {
                            probe(exchange, request);
                        }
                    }
                    case "PUT" -> put(exchange, request);
                    default -> error(exchange, 405, "MethodNotAllowed");
                }
            }
        }

        private void head(HttpExchange exchange) throws IOException {
            var stored = object.get();
            if (missingFault == MissingFault.HEAD_DENIED) {
                exchange.sendResponseHeaders(403, -1);
            } else if (stored == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                metadata(exchange, stored.eTag());
                if (duplicateHeadETag) {
                    exchange.getResponseHeaders().add("ETag", CHANGED_ETAG);
                }
                exchange.getResponseHeaders().set("Content-Length", Integer.toString(stored.bytes().length));
                exchange.sendResponseHeaders(200, -1);
            }
        }

        private void probe(HttpExchange exchange, ObservedRequest request) throws IOException {
            if (!"bytes=0-0".equals(request.range())) {
                error(exchange, 400, "InvalidRange");
                return;
            }
            if (appearOnProbe) {
                object.compareAndSet(null, new Stored(PNG, ETAG));
            }
            var stored = object.get();
            if (stored != null) {
                partial(exchange, stored);
                return;
            }
            var latch = missingProbes;
            latch.countDown();
            try {
                if (!latch.await(4, TimeUnit.SECONDS)) {
                    error(exchange, 500, "InternalError");
                    return;
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                error(exchange, 500, "InternalError");
                return;
            }
            if (missingFault == MissingFault.PROBE_DENIED) {
                error(exchange, 403, "AccessDenied");
            } else if (missingFault == MissingFault.BUCKET_MISSING) {
                error(exchange, 404, "NoSuchBucket");
            } else if (missingFault == MissingFault.UNKNOWN_NOT_FOUND) {
                error(exchange, 404, "Unknown");
            } else {
                error(exchange, 404, "NoSuchKey");
            }
        }

        private void put(HttpExchange exchange, ObservedRequest request) throws IOException {
            puts.incrementAndGet();
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            if (!"*".equals(request.ifNoneMatch()) || request.grantsAcl() || !CONTENT_TYPE.equals(request.contentType())) {
                error(exchange, 400, "InvalidRequest");
                return;
            }
            var fault = putFault.getAndSet(null);
            if (fault == PutFault.CONFLICT) {
                error(exchange, 409, "ConditionalRequestConflict");
            } else if (fault == PutFault.OTHER_PRECONDITION_FAILURE) {
                error(exchange, 412, "Unknown");
            } else if (object.compareAndSet(null, new Stored(bytes, ETAG))) {
                created.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            } else {
                preconditionFailures.incrementAndGet();
                error(exchange, 412, "PreconditionFailed");
            }
        }

        private void read(HttpExchange exchange, ObservedRequest request) throws IOException {
            var fault = readFault.getAndSet(null);
            if (fault == ReadFault.UNAVAILABLE) {
                error(exchange, 503, "SlowDown");
                return;
            }
            if (fault == ReadFault.PRECONDITION_FAILED) {
                object.set(new Stored(PNG, CHANGED_ETAG));
            }
            var stored = Objects.requireNonNull(object.get());
            if (!stored.eTag().equals(request.ifMatch())) {
                error(exchange, 412, "PreconditionFailed");
                return;
            }
            if (fault == ReadFault.PARTIAL) {
                // 요청한 이미지와 바이트가 같아도 일부 범위 응답만으로는 전체 객체를 확인할 수 없다.
                metadata(exchange, stored.eTag());
                int end = stored.bytes().length - 1;
                exchange.getResponseHeaders().set("Content-Range", "bytes 0-" + end + "/" + (end + 2));
                exchange.sendResponseHeaders(206, stored.bytes().length);
                exchange.getResponseBody().write(stored.bytes());
                return;
            }
            if (fault == ReadFault.REPLACED_AFTER_READ) {
                object.set(new Stored(PNG, CHANGED_ETAG));
            }
            metadata(exchange, fault == ReadFault.WRONG_RESPONSE_ETAG ? CHANGED_ETAG : stored.eTag());
            if (fault == ReadFault.WRONG_RESPONSE_MIME) {
                exchange.getResponseHeaders().set("Content-Type", "text/plain");
            }
            if (fault == ReadFault.DUPLICATE_RESPONSE_ETAG) {
                exchange.getResponseHeaders().add("ETag", CHANGED_ETAG);
            }
            byte[] bytes = fault == ReadFault.TOO_LARGE ? Arrays.copyOf(stored.bytes(), PNG.length + 1) : stored.bytes();
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }

        private static void partial(HttpExchange exchange, Stored stored) throws IOException {
            metadata(exchange, stored.eTag());
            exchange.getResponseHeaders().set("Content-Range", "bytes 0-0/" + stored.bytes().length);
            exchange.sendResponseHeaders(206, 1);
            exchange.getResponseBody().write(stored.bytes()[0]);
        }

        private static void metadata(HttpExchange exchange, String eTag) {
            exchange.getResponseHeaders().set("ETag", eTag);
            exchange.getResponseHeaders().set("Content-Type", CONTENT_TYPE);
        }

        private static void error(HttpExchange exchange, int status, String code) throws IOException {
            byte[] body = ("<Error><Code>" + code + "</Code><Message>synthetic storage diagnostic</Message></Error>")
                .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/xml");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }

        @Override
        public void close() {
            http.stop(0);
            executor.shutdownNow();
        }
    }
}
