package com.commercefoundry.ai.client;

import com.commercefoundry.ai.properties.AiProperties;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.LogLevel;
import com.openai.core.Timeout;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.OkHttpClient;

/** 단일 호출 전용 전송. 기존 SDK 클라이언트나 그 커넥션 풀을 공유하지 않는다. */
final class OpenAiSingleDispatchTransport implements AutoCloseable {
    private final OpenAIClient client;
    private final OkHttpClient transport;

    private OpenAiSingleDispatchTransport(OpenAIClient client, OkHttpClient transport) {
        this.client = client;
        this.transport = transport;
    }

    static OpenAiSingleDispatchTransport open(AiProperties properties, Duration requestLimit) {
        Duration request = minimum(properties.requestTimeout(), requestLimit);
        Duration connect = minimum(properties.connectTimeout(), request);
        Duration read = minimum(properties.readTimeout(), request);
        AtomicBoolean dispatched = new AtomicBoolean();
        OkHttpClient transport = new OkHttpClient.Builder()
            .connectTimeout(connect)
            .readTimeout(read)
            .writeTimeout(read)
            .callTimeout(request)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .addNetworkInterceptor(chain -> {
                // HTTP 응답 기반 follow-up(Retry-After: 0 등)도 다시 전송할 수 없다.
                if (!dispatched.compareAndSet(false, true)) {
                    throw new IOException("Second AI dispatch refused");
                }
                return chain.proceed(chain.request());
            })
            .build();
        try {
            var builder = OpenAIOkHttpClient.builder()
                .okHttpClient(transport)
                .apiKey(properties.openai().apiKey())
                .logLevel(LogLevel.OFF)
                .maxRetries(0)
                .timeout(Timeout.builder().connect(connect).read(read).write(read).request(request).build());
            if (properties.openai().baseUrl() != null) {
                builder.baseUrl(properties.openai().baseUrl());
            }
            return new OpenAiSingleDispatchTransport(builder.build(), transport);
        } catch (RuntimeException | Error failure) {
            closeTransport(transport);
            throw failure;
        }
    }

    OpenAIClient client() {
        return client;
    }

    @Override
    public void close() {
        try {
            client.close();
        } finally {
            // SDK는 넘겨받은 OkHttpClient를 빌려 쓴다. 이 호출에서 만든 자원은 여기서 닫는다.
            closeTransport(transport);
        }
    }

    private static void closeTransport(OkHttpClient transport) {
        transport.dispatcher().cancelAll();
        transport.dispatcher().executorService().shutdown();
        transport.connectionPool().evictAll();
    }

    static Duration minimum(Duration configured, Duration limit) {
        return configured.compareTo(limit) <= 0 ? configured : limit;
    }
}
