package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** 조건부 쓰기와 버전 고정 읽기만 흉내 내는 루프백 저장소. 버킷마다 서버를 하나씩 띄우고, 경로와 상관없이 받은 요청을 모두 센다. */
public final class Cafe24LoopbackObjectStorage implements AutoCloseable {

    private final String bucket;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    private final Map<String, Stored> objects = new ConcurrentHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final List<String> created = new CopyOnWriteArrayList<>();
    private final AtomicInteger heads = new AtomicInteger();
    private final S3Client client;
    private final S3Presigner presigner;
    private volatile Predicate<Request> failing = request -> false;
    private volatile Consumer<Request> beforeResponse = request -> {
    };
    private volatile Set<Integer> missedHeads = Set.of();

    public Cafe24LoopbackObjectStorage(String bucket) throws IOException {
        this.bucket = bucket;
        http.setExecutor(executor);
        http.createContext("/", this::handle);
        http.start();
        client = S3Client.builder().endpointOverride(URI.create(endpoint())).region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("synthetic-access", "synthetic-secret")))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).expectContinueEnabled(false).chunkedEncodingEnabled(false).build())
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
            .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofSeconds(2)).socketTimeout(Duration.ofSeconds(10)))
            .overrideConfiguration(override -> override.apiCallTimeout(Duration.ofSeconds(15)).retryStrategy(retry -> retry.maxAttempts(1)))
            .build();
        presigner = S3Presigner.builder().endpointOverride(URI.create(endpoint())).region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("synthetic-access", "synthetic-secret")))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build()).build();
    }

    public String endpoint() {
        return "http://127.0.0.1:" + http.getAddress().getPort();
    }

    /** 이 저장소에 붙은 클라이언트. 저장소와 같이 닫힌다. */
    public S3Client client() {
        return client;
    }

    /** 이 저장소의 주소에 서명한다. 저장소와 같이 닫힌다. */
    public S3Presigner presigner() {
        return presigner;
    }

    public void store(String key, byte[] body, String contentType) {
        objects.put(key, new Stored(body, contentType));
    }

    public void remove(String key) {
        objects.remove(key);
    }

    public Set<String> keys() {
        return Set.copyOf(objects.keySet());
    }

    public byte[] body(String key) {
        return objects.get(key).body();
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }

    public List<String> methods() {
        return requests.stream().map(Request::method).toList();
    }

    /** 새로 만든 객체의 키. 조건부 쓰기에서 진 요청은 없다. */
    public List<String> created() {
        return List.copyOf(created);
    }

    public void clearRequests() {
        requests.clear();
        created.clear();
        heads.set(0);
    }

    /** 맞는 요청은 503 으로 답한다. */
    public void failWhen(Predicate<Request> condition) {
        failing = condition;
    }

    /** 요청을 받은 뒤 답하기 직전에 부른다. 그 사이 다른 작성자가 끼어든 상황을 만든다. */
    public void beforeResponse(Consumer<Request> hook) {
        beforeResponse = hook;
    }

    /** @param order 객체가 있어도 404 로 답할 HEAD 의 순번(1부터) */
    public void missHeads(Integer... order) {
        missedHeads = Set.of(order);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            String prefix = "/" + bucket + "/";
            var request = new Request(method, path.startsWith(prefix) ? path.substring(prefix.length()) : path,
                exchange.getRequestHeaders().getFirst("If-None-Match"));
            requests.add(request);
            byte[] body = exchange.getRequestBody().readAllBytes();
            boolean missedHead = method.equals("HEAD") && missedHeads.contains(heads.incrementAndGet());
            beforeResponse.accept(request);
            Stored stored = objects.get(request.key());
            if (failing.test(request)) {
                error(exchange, method, 503, "SlowDown");
            } else if (method.equals("PUT")) {
                var object = new Stored(body, exchange.getRequestHeaders().getFirst("Content-Type"));
                if (!"*".equals(request.ifNoneMatch()) || objects.putIfAbsent(request.key(), object) != null) {
                    error(exchange, method, 412, "PreconditionFailed");
                    return;
                }
                created.add(request.key());
                exchange.getResponseHeaders().set("ETag", object.eTag());
                exchange.sendResponseHeaders(200, -1);
            } else if (missedHead || stored == null) {
                error(exchange, method, 404, "NoSuchKey");
            } else {
                read(exchange, method, stored);
            }
        }
    }

    private static void read(HttpExchange exchange, String method, Stored stored) throws IOException {
        String ifMatch = exchange.getRequestHeaders().getFirst("If-Match");
        if (ifMatch != null && !ifMatch.equals(stored.eTag())) {
            error(exchange, method, 412, "PreconditionFailed");
            return;
        }
        exchange.getResponseHeaders().set("ETag", stored.eTag());
        exchange.getResponseHeaders().set("Content-Type", stored.contentType());
        if (method.equals("HEAD")) {
            exchange.getResponseHeaders().set("Content-Length", Integer.toString(stored.body().length));
            exchange.sendResponseHeaders(200, -1);
        } else {
            exchange.sendResponseHeaders(200, stored.body().length);
            exchange.getResponseBody().write(stored.body());
        }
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

    public static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override
    public void close() {
        presigner.close();
        client.close();
        http.stop(0);
        executor.shutdownNow();
    }

    /** @param key 버킷 아래의 키. 다른 버킷으로 온 요청이면 경로 전체다 */
    public record Request(String method, String key, String ifNoneMatch) {
    }

    private record Stored(byte[] body, String contentType) {

        String eTag() {
            return "\"" + sha256(body) + "\"";
        }
    }
}
