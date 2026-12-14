package com.commercefoundry.apigateway.route;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

/** 배포 등록 확인이 끝난 합성 Gateway의 고정 루프백 경로를 조회하는 테스트 전용 명령이다. */
public final class GatewayDeployRouteProbe {

    private static final String ADMIN_MODE = "--admin-unread-count";
    private static final String SERVICE = "operations-service";
    private static final int TIMEOUT_MILLIS = 5_000;
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final int MAX_BEARER_BYTES = 8 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final ObjectReader ADMIN_ENVELOPE = JSON.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    private GatewayDeployRouteProbe() {
    }

    public static void main(String[] args) {
        var result = switch (args.length) {
            case 1 -> probeWithinDeadline(args[0], Target.PUBLIC_PROFILE);
            case 2 -> ADMIN_MODE.equals(args[0]) ? probeWithinDeadline(args[1], Target.ADMIN_UNREAD_COUNT) : invalidPort();
            default -> invalidPort();
        };
        var output = result.exitCode() == 0 ? System.out : System.err;
        output.println(SERVICE + " " + result.diagnostic());
        System.exit(result.exitCode());
    }

    private static Result invalidPort() {
        return new Result(2, "INVALID_LOOPBACK_PORT");
    }

    private static Result probeWithinDeadline(String portArgument, Target target) {
        if (!portArgument.matches("[0-9]{1,5}")) {
            return invalidPort();
        }
        int port = Integer.parseInt(portArgument);
        if (port < 1 || port > 65535) {
            return invalidPort();
        }
        var request = new FutureTask<>(() -> probe(port, target));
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

    private static Result probe(int port, Target target) {
        try {
            var connection = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + target.path).toURL().openConnection(Proxy.NO_PROXY);
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(TIMEOUT_MILLIS);
                connection.setReadTimeout(TIMEOUT_MILLIS);
                connection.setRequestMethod("GET");
                if (target == Target.ADMIN_UNREAD_COUNT) {
                    // 합성 JWT는 명령 인자와 환경 변수에 싣지 않는다. 호출자가 표준 입력을 닫아야 한다.
                    byte[] credential = System.in.readNBytes(MAX_BEARER_BYTES + 1);
                    String bearer = new String(credential, StandardCharsets.US_ASCII);
                    if (credential.length > MAX_BEARER_BYTES || !bearer.matches("[A-Za-z0-9._-]+")) {
                        return new Result(2, "INVALID_SYNTHETIC_CREDENTIAL");
                    }
                    connection.setRequestProperty("Authorization", "Bearer " + bearer);
                }
                return classify(connection, connection.getResponseCode(), target);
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

    private static Result classify(HttpURLConnection connection, int status, Target target) throws IOException {
        if (status == -1) {
            return transportFailed();
        }
        if (target == Target.ADMIN_UNREAD_COUNT) {
            switch (status) {
                case 401: return new Result(1, "AUTHENTICATION_FAILED HTTP_401");
                case 403: return new Result(1, "AUTHORIZATION_FAILED HTTP_403");
                case 200: return classifyUnreadCount(readEnvelope(connection, status, target));
                default: break;
            }
        }
        if (status == 200 || status == 503 || (status == 404 && target == Target.PUBLIC_PROFILE)) {
            JsonNode envelope = readEnvelope(connection, status, target);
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

    private static Result classifyUnreadCount(JsonNode envelope) {
        if (envelope != null) {
            JsonNode header = envelope.path("dataHeader");
            JsonNode body = envelope.path("dataBody");
            JsonNode count = body.path("count");
            if (header.path("success").isBoolean() && header.path("success").booleanValue()
                && header.path("resultCode").isNull() && header.path("resultMessage").isNull() && header.path("fieldErrors").isNull()
                && count.isIntegralNumber() && count.canConvertToLong() && count.longValue() >= 0) {
                return new Result(0, "ROUTE_REACHED HTTP_200");
            }
        }
        return new Result(1, "INVALID_SUCCESS_ENVELOPE HTTP_200");
    }

    private static JsonNode readEnvelope(HttpURLConnection connection, int status, Target target) throws IOException {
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
                throw new IOException("Incomplete probe response");
            }
            try {
                return target == Target.ADMIN_UNREAD_COUNT ? ADMIN_ENVELOPE.readTree(body) : JSON.readTree(body);
            } catch (JacksonException exception) {
                return null;
            }
        }
    }

    private enum Target {
        PUBLIC_PROFILE("/api/v1/store/profile"),
        ADMIN_UNREAD_COUNT("/api/v1/admin/notifications/unread-count");

        private final String path;

        Target(String path) {
            this.path = path;
        }
    }

    private record Result(int exitCode, String diagnostic) {
    }
}
