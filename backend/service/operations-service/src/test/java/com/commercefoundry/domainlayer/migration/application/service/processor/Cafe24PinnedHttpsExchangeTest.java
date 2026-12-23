package com.commercefoundry.domainlayer.migration.application.service.processor;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.Reason;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.Rejected;
import com.commercefoundry.storage.image.ImageFormat;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Cafe24PinnedHttpsExchangeTest {

    private static final String HOST = "catalog-images.test";
    private static final String TARGET = "/size%20table?version=%2Ffixture&rev=1";
    private static final InetAddress LOOPBACK = address("7f000001");
    private static final InetAddress VALIDATED = address("97582c0b");
    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a01");

    @TempDir
    static Path certificateDir;

    private static SSLContext serverTls;
    private static SSLContext clientTls;
    private static X509TrustManager clientTrust;

    @BeforeAll
    static void createAnIsolatedTrustStore() throws Exception {
        String fixturePassword = "fixture-only";
        Path storeFile = certificateDir.resolve("local-server.p12");
        var keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process process = new ProcessBuilder(keytool, "-genkeypair", "-alias", "local", "-keyalg", "RSA",
            "-dname", "CN=fixture-only", "-ext", "SAN=dns:" + HOST, "-ext", "EKU=serverAuth",
            "-validity", "2", "-storetype", "PKCS12", "-keystore", storeFile.toString(),
            "-storepass", fixturePassword, "-noprompt")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertThat(process.waitFor(20, TimeUnit.SECONDS)).as("local certificate generation").isTrue();
            assertThat(process.exitValue()).isZero();
        } finally {
            process.destroyForcibly();
        }
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(storeFile)) {
            keys.load(input, fixturePassword.toCharArray());
        }
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, fixturePassword.toCharArray());
        serverTls = SSLContext.getInstance("TLS");
        serverTls.init(keyManagers.getKeyManagers(), null, null);

        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null);
        trust.setCertificateEntry("local", keys.getCertificate("local"));
        var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trust);
        clientTrust = (X509TrustManager) trustManagers.getTrustManagers()[0];
        clientTls = SSLContext.getInstance("TLS");
        clientTls.init(null, trustManagers.getTrustManagers(), null);
    }

    @Test
    void dialsTheValidatedAddressAndKeepsTheApprovedTlsNameAndRawTarget() throws Exception {
        var resolutions = new AtomicInteger();
        try (var peer = new LocalPeer(socket -> {
            RequestSeen request = readRequest(socket);
            assertThat(request.sni()).containsExactly(new SNIHostName(HOST));
            assertThat(request.line()).isEqualTo("GET " + TARGET + " HTTP/1.1");
            assertThat(request.headers()).contains("Host: " + HOST, "Accept-Encoding: identity", "Connection: close");
            assertThat(request.headers()).noneMatch(line -> line.startsWith("Authorization:") || line.startsWith("Cookie:"));
            reply(socket, "200 OK", "Content-Length: " + PNG.length + "\r\n", PNG);
            assertClosedByClient(socket);
        })) {
            var image = validator(peer, HOST, TARGET, Duration.ofSeconds(2), Duration.ofSeconds(4), resolutions).fetch(url(HOST, TARGET));

            assertThat(image.format()).isEqualTo(ImageFormat.PNG);
            assertThat(image.body()).containsExactly(PNG);
            assertThat(resolutions.get()).isOne();
            peer.assertOnePinnedDialAndFinish();
        }
    }

    @Test
    void refusesATrustedCertificateForADifferentDnsNameBeforeSendingHttp() throws Exception {
        String differentHost = "other-images.test";
        try (var peer = new LocalPeer(Cafe24PinnedHttpsExchangeTest::assertClosedByClient)) {
            var validator = validator(peer, differentHost, TARGET, Duration.ofSeconds(2), Duration.ofSeconds(4), new AtomicInteger());

            rejected(validator, url(differentHost, TARGET), Reason.EXCHANGE_FAILED);
            peer.assertOnePinnedDialAndFinish();
        }
    }

    @Test
    void rejectsAnApprovedTargetWhenTheClientWouldNormalizeItsPath() throws Exception {
        String target = "/draft/../chart";
        try (var peer = new LocalPeer(socket -> { throw new AssertionError("a changed target was sent"); })) {
            var validator = validator(peer, HOST, target, Duration.ofSeconds(2), Duration.ofSeconds(4), new AtomicInteger());

            rejected(validator, url(HOST, target), Reason.EXCHANGE_FAILED);
            assertThat(peer.dials).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"302 Found", "307 Temporary Redirect", "503 Service Unavailable"})
    void refusesRedirectAndRetryResponsesWithoutAFurtherDial(String status) throws Exception {
        try (var peer = new LocalPeer(socket -> {
            readRequest(socket);
            reply(socket, status, "Location: https://other-images.test/chart\r\nRetry-After: 0\r\nContent-Length: 100\r\n", new byte[0]);
            assertClosedByClient(socket);
        })) {
            var validator = validator(peer, HOST, TARGET, Duration.ofSeconds(2), Duration.ofSeconds(4), new AtomicInteger());

            rejected(validator, url(HOST, TARGET), status.startsWith("3") ? Reason.REDIRECT : Reason.RESPONSE_UNAVAILABLE);
            peer.assertOnePinnedDialAndFinish();
        }
    }

    @Test
    void readsACompleteImageDelimitedByConnectionClose() throws Exception {
        try (var peer = new LocalPeer(socket -> {
            readRequest(socket);
            reply(socket, "200 OK", "Connection: close\r\n", PNG);
        })) {
            var validator = validator(peer, HOST, TARGET, Duration.ofSeconds(2), Duration.ofSeconds(4), new AtomicInteger());

            assertThat(validator.fetch(url(HOST, TARGET)).body()).containsExactly(PNG);
            peer.assertOnePinnedDialAndFinish();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Content-Length: 9\r\nContent-Length: 10\r\n",
        "Content-Length: 9\r\nTransfer-Encoding: chunked\r\n",
        "Content-Length: 9, 9\r\n",
        "Content-Length : 9\r\n",
        "Transfer-Encoding: chunked\r\n",
        "Transfer-Encoding: gzip\r\n",
        "Content-Encoding: gzip\r\n"
    })
    void rejectsAmbiguousFramingOrEncodedBodiesAndClosesThePeer(String headers) throws Exception {
        try (var peer = new LocalPeer(socket -> {
            readRequest(socket);
            reply(socket, "200 OK", headers, new byte[0]);
            assertClosedByClient(socket);
        })) {
            var validator = validator(peer, HOST, TARGET, Duration.ofSeconds(2), Duration.ofSeconds(4), new AtomicInteger());

            rejected(validator, url(HOST, TARGET), Reason.EXCHANGE_FAILED);
            peer.assertOnePinnedDialAndFinish();
        }
    }

    @Test
    void idleBodyReadTimesOutAndClosesBeforeTheOverallDeadline() throws Exception {
        try (var peer = new LocalPeer(socket -> {
            readRequest(socket);
            reply(socket, "200 OK", "Content-Length: 40\r\n", PNG);
            assertClosedByClient(socket);
        })) {
            var validator = validator(peer, HOST, TARGET, Duration.ofMillis(600), Duration.ofSeconds(8), new AtomicInteger());

            long started = System.nanoTime();
            rejected(validator, url(HOST, TARGET), Reason.EXCHANGE_FAILED);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
            peer.assertOnePinnedDialAndFinish();
        }
    }

    @Test
    void overallDeadlineClosesEvenWhenThePeerKeepsSendingBodyBytes() throws Exception {
        var chunks = new AtomicInteger();
        try (var peer = new LocalPeer(socket -> {
            readRequest(socket);
            reply(socket, "200 OK", "Content-Length: " + (PNG.length + 36) + "\r\n", PNG);
            try {
                for (int index = 0; index < 36; index++) {
                    socket.getOutputStream().write(1);
                    socket.getOutputStream().flush();
                    chunks.incrementAndGet();
                    Thread.sleep(120);
                }
            } catch (SocketException | SSLException disconnected) {
                return;
            }
            throw new AssertionError("the client did not close while body bytes were arriving");
        })) {
            var validator = validator(peer, HOST, TARGET, Duration.ofSeconds(1), Duration.ofMillis(1800), new AtomicInteger());

            rejected(validator, url(HOST, TARGET), Reason.EXCHANGE_FAILED);
            peer.assertOnePinnedDialAndFinish();
            assertThat(chunks.get()).isGreaterThan(1);
        }
    }

    private static Cafe24ManagedImageFetchValidator validator(LocalPeer peer, String host, String target, Duration read, Duration total,
        AtomicInteger resolutions) {
        var exchange = new Cafe24PinnedHttpsExchange(Duration.ofSeconds(2), read, total, peer.sockets, clientTls, clientTrust);
        return new Cafe24ManagedImageFetchValidator(Set.of(host), Set.of(url(host, target)), requestedHost -> {
            assertThat(requestedHost).isEqualTo(host);
            resolutions.incrementAndGet();
            return List.of(VALIDATED);
        }, exchange);
    }

    private static void rejected(Cafe24ManagedImageFetchValidator validator, String source, Reason reason) {
        assertThatThrownBy(() -> validator.fetch(source)).isInstanceOfSatisfying(Rejected.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure.getCause()).isNull();
        });
    }

    private static String url(String host, String target) {
        return "https://" + host + target;
    }

    private static InetAddress address(String hexadecimal) {
        try {
            return InetAddress.getByAddress(HexFormat.of().parseHex(hexadecimal));
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }

    private static RequestSeen readRequest(SSLSocket socket) throws IOException {
        socket.startHandshake();
        var session = (ExtendedSSLSession) socket.getSession();
        var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), US_ASCII));
        String requestLine = reader.readLine();
        var headers = new ArrayList<String>();
        for (String line = reader.readLine(); line != null && !line.isEmpty(); line = reader.readLine()) {
            headers.add(line);
        }
        return new RequestSeen(requestLine, headers, session.getRequestedServerNames());
    }

    private static void reply(SSLSocket socket, String status, String headers, byte[] bytes) throws IOException {
        var output = socket.getOutputStream();
        output.write(("HTTP/1.1 " + status + "\r\nContent-Type: image/png\r\n" + headers + "\r\n").getBytes(US_ASCII));
        output.write(bytes);
        output.flush();
    }

    private static void assertClosedByClient(SSLSocket socket) throws IOException {
        try {
            assertThat(socket.getInputStream().read()).isEqualTo(-1);
        } catch (SocketException | SSLException disconnected) {
            // TLS가 정상 종료 신호 대신 연결 종료를 관측할 수도 있다.
        }
    }

    private record RequestSeen(String line, List<String> headers, List<SNIServerName> sni) {
    }

    @FunctionalInterface
    private interface PeerAction {
        void accept(SSLSocket socket) throws Exception;
    }

    /** 운영 전송기가 요청한 숫자 주소와 443을 가로채 실제 연결을 임의 루프백 포트에만 만든다. */
    private static final class LocalPeer implements AutoCloseable {

        private final SSLServerSocket listener;
        private final AtomicReference<SSLSocket> accepted = new AtomicReference<>();
        private final List<SocketAddress> dials = new CopyOnWriteArrayList<>();
        private final FutureTask<Void> worker;
        private final Cafe24PinnedHttpsExchange.DirectSocketFactory sockets = new Cafe24PinnedHttpsExchange.DirectSocketFactory() {
            @Override
            public Socket createSocket() {
                return new Socket(Proxy.NO_PROXY) {
                    @Override
                    public void connect(SocketAddress target, int timeout) throws IOException {
                        dials.add(target);
                        if (!new InetSocketAddress(VALIDATED, 443).equals(target)) {
                            throw new IOException("only the synthetic pinned endpoint may be dialed");
                        }
                        super.connect(new InetSocketAddress(LOOPBACK, listener.getLocalPort()), timeout);
                    }
                };
            }
        };

        private LocalPeer(PeerAction action) throws Exception {
            listener = (SSLServerSocket) serverTls.getServerSocketFactory().createServerSocket(0, 4, LOOPBACK);
            listener.setSoTimeout(8000);
            worker = new FutureTask<>(() -> {
                try (var socket = (SSLSocket) listener.accept()) {
                    accepted.set(socket);
                    socket.setSoTimeout(6000);
                    action.accept(socket);
                }
                return null;
            });
            Thread.startVirtualThread(worker);
        }

        private void assertOnePinnedDialAndFinish() throws Exception {
            worker.get(9, TimeUnit.SECONDS);
            assertThat(dials).containsExactly(new InetSocketAddress(VALIDATED, 443));
        }

        @Override
        public void close() throws IOException {
            try {
                listener.close();
                SSLSocket socket = accepted.get();
                if (socket != null) {
                    socket.close();
                }
            } finally {
                worker.cancel(true);
            }
        }
    }
}
