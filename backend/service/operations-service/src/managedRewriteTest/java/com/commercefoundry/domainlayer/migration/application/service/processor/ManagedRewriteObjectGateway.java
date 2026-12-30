package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/** Operations 전체 GET과 Product 범위 GET이 같은 합성 객체를 읽는 루프백 게이트웨이. 버킷 하나와 그 버킷이 받는 키 형식만 안다. */
final class ManagedRewriteObjectGateway implements AutoCloseable {

    static final String BUCKET = "d5-rewrite-fixture";

    private static final Pattern MANAGED_KEY = Pattern.compile("products/migrated/[0-9a-f]{64}\\.(jpg|png|webp)");

    private final String bucket;
    private final Pattern keys;
    private final HttpServer server;
    private final Map<String, ObjectData> objects = new ConcurrentHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile String staleReadKey;

    ManagedRewriteObjectGateway() throws IOException {
        this(BUCKET, MANAGED_KEY);
    }

    ManagedRewriteObjectGateway(String bucket, Pattern keys) throws IOException {
        this.bucket = bucket;
        this.keys = keys;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/" + bucket + "/", this::handle);
        server.start();
    }

    URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    Set<String> storedKeys() {
        return Set.copyOf(objects.keySet());
    }

    ObjectData stored(String key) {
        return objects.get(key);
    }

    void rejectVersionedRangeFor(String key) {
        staleReadKey = key;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String key = exchange.getRequestURI().getRawPath().substring(bucket.length() + 2);
            var headers = exchange.getRequestHeaders();
            var request = new Request(exchange.getRequestMethod(), key, headers.getFirst("If-None-Match"),
                headers.getFirst("If-Match"), headers.getFirst("Range"));
            requests.add(request);
            if (!keys.matcher(key).matches()) {
                error(exchange, 400, "InvalidRequest");
                return;
            }
            switch (request.method()) {
                case "HEAD" -> head(exchange, objects.get(key));
                case "PUT" -> put(exchange, request);
                case "GET" -> get(exchange, request, objects.get(key));
                default -> error(exchange, 405, "MethodNotAllowed");
            }
        }
    }

    private void put(HttpExchange exchange, Request request) throws IOException {
        if (!"*".equals(request.ifNoneMatch()) || exchange.getRequestHeaders().containsKey("x-amz-acl")) {
            error(exchange, 400, "InvalidRequest");
            return;
        }
        byte[] bytes = exchange.getRequestBody().readAllBytes();
        String mime = exchange.getRequestHeaders().getFirst("Content-Type");
        int name = request.key().lastIndexOf('/') + 1;
        String tag = "\"" + request.key().substring(name, name + 16) + "\"";
        if (objects.putIfAbsent(request.key(), new ObjectData(bytes, mime, tag)) != null) {
            error(exchange, 412, "PreconditionFailed");
            return;
        }
        exchange.sendResponseHeaders(200, -1);
    }

    private static void head(HttpExchange exchange, ObjectData object) throws IOException {
        if (object == null) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        metadata(exchange, object);
        exchange.getResponseHeaders().set("Content-Length", Integer.toString(object.bytes().length));
        exchange.sendResponseHeaders(200, -1);
    }

    private void get(HttpExchange exchange, Request request, ObjectData object) throws IOException {
        if (object == null) {
            error(exchange, 404, "NoSuchKey");
            return;
        }
        if (request.range() != null && request.key().equals(staleReadKey)) {
            error(exchange, 412, "PreconditionFailed");
            return;
        }
        if (!object.eTag().equals(request.ifMatch())) {
            error(exchange, 412, "PreconditionFailed");
            return;
        }
        metadata(exchange, object);
        if (request.range() == null) {
            exchange.sendResponseHeaders(200, object.bytes().length);
        } else {
            if (!("bytes=0-" + object.bytes().length).equals(request.range())) {
                error(exchange, 416, "InvalidRange");
                return;
            }
            exchange.getResponseHeaders().set("Content-Range", "bytes 0-" + (object.bytes().length - 1) + "/" + object.bytes().length);
            exchange.sendResponseHeaders(206, object.bytes().length);
        }
        exchange.getResponseBody().write(object.bytes());
    }

    private static void metadata(HttpExchange exchange, ObjectData object) {
        exchange.getResponseHeaders().set("ETag", object.eTag());
        exchange.getResponseHeaders().set("Content-Type", object.mime());
    }

    private static void error(HttpExchange exchange, int status, String code) throws IOException {
        byte[] body = ("<Error><Code>" + code + "</Code><Message>synthetic object gateway</Message></Error>").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/xml");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    record Request(String method, String key, String ifNoneMatch, String ifMatch, String range) {
    }

    record ObjectData(byte[] bytes, String mime, String eTag) {
    }
}
