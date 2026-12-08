package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.Exchange;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.PinnedRequest;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.RawResponse;
import java.io.FilterInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import javax.net.SocketFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.X509TrustManager;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.CookieJar;
import okhttp3.EventListener;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;

/** 검증된 카페24 이미지의 단일 HTTPS 읽기. 연결 풀과 재시도 정책을 다른 클라이언트와 공유하지 않는다. */
final class Cafe24PinnedHttpsExchange implements Exchange {

    private static final Pattern HEADER_NAME = Pattern.compile("[!#$%&'*+.^_\\x60|~0-9A-Za-z-]+");

    private final Duration connectTimeout;
    private final Duration readTimeout;
    private final Duration callTimeout;
    private final SocketFactory sockets;
    private final SSLContext sslContext;
    private final X509TrustManager trustManager;

    Cafe24PinnedHttpsExchange(Duration connectTimeout, Duration readTimeout, Duration callTimeout) {
        this(connectTimeout, readTimeout, callTimeout, new DirectSocketFactory(), null, null);
    }

    /** 합성 전송 시험에서만 루프백 소켓과 전용 신뢰 저장소를 주입한다. */
    Cafe24PinnedHttpsExchange(Duration connectTimeout, Duration readTimeout, Duration callTimeout,
        SocketFactory sockets, SSLContext sslContext, X509TrustManager trustManager) {
        this.connectTimeout = requireTimeout(connectTimeout);
        this.readTimeout = requireTimeout(readTimeout);
        this.callTimeout = requireTimeout(callTimeout);
        this.sockets = Objects.requireNonNull(sockets);
        if ((sslContext == null) != (trustManager == null)) {
            throw new IllegalArgumentException("이관 이미지 TLS 시험 설정이 일치하지 않습니다.");
        }
        this.sslContext = sslContext;
        this.trustManager = trustManager;
    }

    @Override
    public RawResponse get(PinnedRequest target) throws IOException {
        Request request = new Request.Builder().url(requestUrl(target)).get()
            .header("Connection", "close")
            .header("Accept-Encoding", "identity")
            .build();
        var pool = new ConnectionPool(0, 1, TimeUnit.SECONDS);
        Call call = client(target, pool).newCall(request);
        Response response = null;
        try {
            response = call.execute();
            return responseOf(call, response, pool);
        } catch (IOException | RuntimeException failure) {
            close(call, response, pool);
            throw failure;
        }
    }

    private OkHttpClient client(PinnedRequest target, ConnectionPool pool) {
        var connecting = new AtomicBoolean();
        var dispatched = new AtomicBoolean();
        var builder = new OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY).socketFactory(sockets).connectionPool(pool)
            .dns(host -> {
                if (!target.host().equals(host)) {
                    throw new UnknownHostException("승인한 이미지 호스트와 다릅니다.");
                }
                return List.of(target.address());
            })
            .eventListener(new EventListener() {
                @Override
                public void connectStart(Call call, InetSocketAddress address, Proxy proxy) {
                    if (!target.address().equals(address.getAddress()) || address.getPort() != 443 || proxy.type() != Proxy.Type.DIRECT
                        || !connecting.compareAndSet(false, true)) {
                        throw new IllegalStateException("검증된 이미지 목적지에 한 번만 직접 연결할 수 있습니다.");
                    }
                }
            })
            .protocols(List.of(Protocol.HTTP_1_1)).cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(connectTimeout).readTimeout(readTimeout).writeTimeout(readTimeout).callTimeout(callTimeout)
            .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
            .addNetworkInterceptor(chain -> {
                if (!dispatched.compareAndSet(false, true)) {
                    throw new IOException("이미지 요청을 다시 전송할 수 없습니다.");
                }
                Response response = chain.proceed(chain.request());
                // OkHttp는 연결 실패 재시도와 별도로 503의 Retry-After를 따라갈 수 있다.
                return response.code() == 503 ? response.newBuilder().removeHeader("Retry-After").build() : response;
            });
        if (sslContext != null) {
            builder.sslSocketFactory(sslContext.getSocketFactory(), trustManager);
        }
        return builder.build();
    }

    private static HttpUrl requestUrl(PinnedRequest target) throws IOException {
        HttpUrl url = HttpUrl.get("https://" + target.host() + target.requestTarget());
        String encodedTarget = url.encodedQuery() == null ? url.encodedPath() : url.encodedPath() + "?" + url.encodedQuery();
        if (!encodedTarget.equals(target.requestTarget())) {
            throw new IOException("승인된 이미지 경로와 쿼리를 그대로 전송할 수 없습니다.");
        }
        return url;
    }

    private static RawResponse responseOf(Call call, Response response, ConnectionPool pool) throws IOException {
        var lengths = response.headers("Content-Length");
        var transfers = response.headers("Transfer-Encoding");
        var encodings = response.headers("Content-Encoding");
        var types = response.headers("Content-Type");
        // 청크 제어줄은 디코딩된 이미지 바이트 상한에 포함되지 않는다.
        if (!transfers.isEmpty() || lengths.size() > 1 || types.size() > 1
            || !absentOrSingle(encodings, "identity")
            || response.headers().names().stream().anyMatch(name -> !HEADER_NAME.matcher(name).matches())) {
            throw new IOException("이미지 응답의 본문 경계가 모호합니다.");
        }
        Long length = lengths.isEmpty() ? null : declaredLength(lengths.getFirst());
        if (response.body() == null) {
            throw new IOException("이미지 응답 본문을 열 수 없습니다.");
        }
        var body = new FilterInputStream(response.body().byteStream()) {
            private boolean closed;

            @Override
            public void close() {
                if (!closed) {
                    closed = true;
                    Cafe24PinnedHttpsExchange.close(call, response, pool);
                }
            }
        };
        return new RawResponse(response.code(), length, types.isEmpty() ? null : types.getFirst(), body);
    }

    private static boolean absentOrSingle(List<String> values, String expected) {
        return values.isEmpty() || (values.size() == 1 && expected.equalsIgnoreCase(values.getFirst()));
    }

    private static long declaredLength(String value) throws IOException {
        if (value.isEmpty() || !value.chars().allMatch(character -> character >= '0' && character <= '9')) {
            throw new IOException("이미지 응답 길이가 올바르지 않습니다.");
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw new IOException("이미지 응답 길이가 올바르지 않습니다.");
        }
    }

    private static void close(Call call, Response response, ConnectionPool pool) {
        call.cancel();
        try {
            if (response != null) {
                response.close();
            }
        } finally {
            pool.evictAll();
        }
    }

    private static Duration requireTimeout(Duration value) {
        Objects.requireNonNull(value);
        if (value.compareTo(Duration.ofMillis(1)) < 0 || value.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("이관 이미지 제한 시간은 밀리초 단위 양수여야 합니다.");
        }
        return value;
    }

    /** JDK 전역 SOCKS 설정도 이 연결에는 적용하지 않는다. */
    static class DirectSocketFactory extends SocketFactory {

        @Override
        public Socket createSocket() {
            return new Socket(Proxy.NO_PROXY);
        }

        @Override
        public Socket createSocket(String host, int port) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Socket createSocket(InetAddress host, int port) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Socket createSocket(InetAddress host, int port, InetAddress localHost, int localPort) {
            throw new UnsupportedOperationException();
        }
    }
}
