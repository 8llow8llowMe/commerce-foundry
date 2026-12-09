package com.commercefoundry.apigateway.route;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 배포 등록 확인이 끝난 합성 Gateway의 익명 경로만 조회하는 테스트 전용 명령이다. */
public final class GatewayDeployRouteProbe {

    private static final String PATH = "/api/v1/store/profile";
    private static final String SERVICE = "operations-service";
    private static final int TIMEOUT_MILLIS = 5_000;
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private GatewayDeployRouteProbe() {
    }

    public static void main(String[] args) {
        var result = args.length == 1 && args[0].matches("[0-9]{1,5}")
            ? probeWithinDeadline(Integer.parseInt(args[0]))
            : invalidPort();
        var output = result.exitCode() == 0 ? System.out : System.err;
        output.println(SERVICE + " " + result.diagnostic());
        System.exit(result.exitCode());
    }

    private static Result invalidPort() {
        return new Result(2, "INVALID_LOOPBACK_PORT");
    }

    private static Result probeWithinDeadline(int port) {
        if (port < 1 || port > 65535) {
            return invalidPort();
        }
        var request = new FutureTask<>(() -> probe(port));
        Thread.ofVirtual().start(request);
        try {
            return request.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return transportFailed();
        } catch (ExecutionException | TimeoutException exception) {
            return transportFailed();
        } finally {
            request.cancel(true);
        }
    }

    private static Result probe(int port) {
        try {
            var connection = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + PATH).toURL().openConnection(Proxy.NO_PROXY);
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(TIMEOUT_MILLIS);
                connection.setReadTimeout(TIMEOUT_MILLIS);
                connection.setRequestMethod("GET");
                return classify(connection, connection.getResponseCode());
            } finally {
                connection.disconnect();
            }
        } catch (IOException exception) {
            return transportFailed();
        }
    }

    private static Result transportFailed() {
        return new Result(1, "TRANSPORT_FAILED");
    }

    private static Result classify(HttpURLConnection connection, int status) throws IOException {
        if (status == -1) {
            return transportFailed();
        }
        if (status == 200 || status == 404 || status == 503) {
            JsonNode envelope = readEnvelope(connection, status);
            if (envelope != null) {
                JsonNode header = envelope.path("dataHeader");
                JsonNode success = header.path("success");
                String code = header.path("resultCode").asString(null);
                if (status == 200 && success.isBoolean() && success.booleanValue() && !header.hasNonNull("resultCode") && envelope.path("dataBody").isObject()) {
                    return new Result(0, "ROUTE_REACHED HTTP_200");
                }
                if (success.isBoolean() && !success.booleanValue()) {
                    if (status == 404 && "STORE_PROFILE_001".equals(code)) {
                        return new Result(0, "ROUTE_REACHED HTTP_404 STORE_PROFILE_001");
                    }
                    if (status == 503 && "GATEWAY_002".equals(code)) {
                        return new Result(1, "ROUTING_FAILED HTTP_503 GATEWAY_002");
                    }
                }
            }
        }
        return new Result(1, "UNEXPECTED_RESPONSE HTTP_" + status);
    }

    private static JsonNode readEnvelope(HttpURLConnection connection, int status) throws IOException {
        long length = connection.getContentLengthLong();
        if (length > MAX_BODY_BYTES) {
            return null;
        }
        try (InputStream input = status == 200 ? connection.getInputStream() : connection.getErrorStream()) {
            if (input == null) {
                return null;
            }
            byte[] body = input.readNBytes(MAX_BODY_BYTES + 1);
            if (body.length > MAX_BODY_BYTES) {
                return null;
            }
            if (length >= 0 && body.length != length) {
                throw new IOException("Incomplete profile response");
            }
            try {
                return JSON.readTree(body);
            } catch (JacksonException exception) {
                return null;
            }
        }
    }

    private record Result(int exitCode, String diagnostic) {
    }
}
