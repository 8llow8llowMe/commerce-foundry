package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 루프백 전용 합성 Responses 서버. 받은 요청을 쌓고, 넣어 둔 응답을 순서대로 하나씩 돌려준다. */
final class AssistantResponsesStub implements AutoCloseable {

    static final String TERRA = "gpt-6.1-terra";
    static final String SOL = "gpt-6.2-sol";
    static final String ASTRA = "gpt-6.3-astra";
    static final ObjectMapper JSON = JsonMapper.builder().build();

    final Queue<JsonNode> requests = new ConcurrentLinkedQueue<>();
    private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpServer server = start();

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void reply(ObjectNode response) {
        reply(200, response.toString(), 0);
    }

    void reply(int status, String body, long delayMillis) {
        replies.add(new Reply(status, body, delayMillis));
    }

    boolean hasUnusedReplies() {
        return !replies.isEmpty();
    }

    /** 입력 12(캐시 4) · 출력 5(추론 3) 토큰을 쓴 정상 응답. 시험마다 필요한 칸만 바꾼다. */
    static ObjectNode success(String model, String text) {
        var response = JSON.createObjectNode();
        response.put("id", "resp_synthetic").put("object", "response").put("status", "completed").put("model", model);
        var message = response.putArray("output").addObject().put("type", "message").put("id", "msg_synthetic")
            .put("role", "assistant").put("status", "completed");
        message.putArray("content").addObject().put("type", "output_text").put("text", text).putArray("annotations");
        var usage = response.putObject("usage").put("input_tokens", 12).put("output_tokens", 5);
        usage.putObject("input_tokens_details").put("cached_tokens", 4);
        usage.putObject("output_tokens_details").put("reasoning_tokens", 3);
        return response;
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    private HttpServer start() {
        try {
            HttpServer created = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            created.setExecutor(executor);
            created.createContext("/responses", exchange -> {
                try (exchange) {
                    requests.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
                    Reply reply = replies.remove();
                    if (reply.delayMillis() > 0) {
                        Thread.sleep(reply.delayMillis());
                    }
                    byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(reply.status(), bytes.length);
                    exchange.getResponseBody().write(bytes);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            created.start();
            return created;
        } catch (IOException failure) {
            throw new IllegalStateException("Could not start synthetic Responses server", failure);
        }
    }

    private record Reply(int status, String body, long delayMillis) {
    }
}
