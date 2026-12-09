package com.commercefoundry.domainlayer.member.adapter.out.client.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.global.properties.AdminPasswordResetProperties;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(OutputCaptureExtension.class)
class AdminPasswordResetSmtpTransportTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final String SMTP_USER = "fixture-smtp-user";
    private static final String SMTP_PASSWORD = "fixture-only-password";
    private static final String RECIPIENT = "operator@example.com";
    private static final String RESET_URL = "https://admin.example.com/reset";
    private static final String RESET_TOKEN = "synthetic-reset-token";
    private static final String LINK = RESET_URL + "#token=" + RESET_TOKEN;
    private static final String SMTP_DIAGNOSTIC = "synthetic-smtp-diagnostic";

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void doesNotAuthenticateOrTransmitMailWithoutACompletedStartTls(boolean offersStartTls, CapturedOutput output) throws Exception {
        try (var worker = Executors.newVirtualThreadPerTaskExecutor(); var server = new ServerSocket()) {
            server.bind(new InetSocketAddress(InetAddress.getByName(LOOPBACK), 0));
            server.setSoTimeout(5_000);
            var commands = worker.submit(() -> serveSmtp(server, offersStartTls));
            var failure = catchThrowableOfType(
                () -> adapter(server).send(RECIPIENT, LINK), MemberException.class);

            assertSanitizedFailure(failure);
            // QUIT은 연결 정리 명령이다. 나머지 전송 기록에는 인증·수신자·메일 본문 명령이 없어야 한다.
            assertThat(commands.get(6, TimeUnit.SECONDS).stream().filter(command -> !command.equals("QUIT")).toList())
                .containsExactlyElementsOf(offersStartTls ? List.of("EHLO", "STARTTLS") : List.of("EHLO"));
            assertSanitizedOutput(output);
            assertNoReconnect(server);
        }
    }

    @Nested
    class AfterStartTls {

        @TempDir
        static Path certificateDir;
        private static SSLContext serverTls;
        private static SSLContext clientTls;

        @BeforeAll
        static void createLoopbackTlsContexts() throws Exception {
            String fixturePassword = "fixture-store-only";
            Path storeFile = certificateDir.resolve("loopback.p12");
            Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
            Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "loopback",
                "-keyalg", "RSA", "-dname", "CN=loopback", "-ext", "SAN=ip:" + LOOPBACK, "-ext", "EKU=serverAuth",
                "-validity", "2", "-storetype", "PKCS12", "-keystore", storeFile.toString(),
                "-storepass", fixturePassword, "-noprompt")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            try {
                assertThat(process.waitFor(20, TimeUnit.SECONDS)).as("loopback certificate generation").isTrue();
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
            trust.setCertificateEntry("loopback", keys.getCertificate("loopback"));
            var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(trust);
            clientTls = SSLContext.getInstance("TLS");
            clientTls.init(null, trustManagers.getTrustManagers(), null);
        }

        @ParameterizedTest
        @EnumSource(SmtpOutcome.class)
        void handlesRecipientRejectionAndFinalDataOutcomesWithoutResending(SmtpOutcome outcome, CapturedOutput output) throws Exception {
            try (var worker = Executors.newVirtualThreadPerTaskExecutor(); var server = new ServerSocket()) {
                server.bind(new InetSocketAddress(InetAddress.getByName(LOOPBACK), 0));
                server.setSoTimeout(5_000);
                var transaction = worker.submit(() -> {
                    handleTransaction(server, outcome);
                    return null;
                });
                var adapter = adapter(server);
                // 운영 전송기 한 개에만 시험 인증서의 신뢰를 추가한다. 호스트명 검증은 유지한다.
                var sender = (JavaMailSenderImpl) ReflectionTestUtils.getField(adapter, "sender");
                sender.getJavaMailProperties().put("mail.smtp.ssl.socketFactory", clientTls.getSocketFactory());

                var failure = catchThrowableOfType(() -> adapter.send(RECIPIENT, LINK), MemberException.class);

                transaction.get(6, TimeUnit.SECONDS);
                if (outcome == SmtpOutcome.ACCEPTED) {
                    assertThat(failure).isNull();
                } else {
                    assertSanitizedFailure(failure);
                }
                assertSanitizedOutput(output);
                assertNoReconnect(server);
            }
        }

        private static void handleTransaction(ServerSocket server, SmtpOutcome outcome) throws IOException {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(5_000);
                var plainInput = reader(socket);
                var plainOutput = writer(socket);
                reply(plainOutput, "220 loopback SMTP ready");
                expectCommand(plainInput, "EHLO");
                reply(plainOutput, "250-loopback", "250 STARTTLS");
                expectCommand(plainInput, "STARTTLS");
                reply(plainOutput, "220 2.0.0 Ready to start TLS");
                try (var tls = (SSLSocket) serverTls.getSocketFactory().createSocket(socket, LOOPBACK, socket.getPort(), true)) {
                    tls.setUseClientMode(false);
                    tls.startHandshake();
                    var input = reader(tls);
                    var output = writer(tls);
                    expectCommand(input, "EHLO");
                    reply(output, "250-loopback", "250 AUTH PLAIN");
                    expectCommand(input, "AUTH");
                    reply(output, "235 2.7.0 Authenticated");
                    expectCommand(input, "MAIL");
                    reply(output, "250 2.1.0 Sender OK");
                    assertThat(("RCPT TO:<" + RECIPIENT + ">").equals(input.readLine())).as("SMTP fixture recipient").isTrue();
                    if (outcome.rejectsRecipient) {
                        reply(output, outcome.reply + " " + SMTP_DIAGNOSTIC);
                        // 수신자 거절 뒤에는 DATA나 재전송 없이 연결만 정리한다.
                        finishTransaction(input, output);
                        return;
                    }
                    reply(output, "250 2.1.5 Recipient OK");
                    expectCommand(input, "DATA");
                    reply(output, "354 End data with <CRLF>.<CRLF>");
                    // 본문은 보관하지 않고 종료점까지 수신해야 최종 응답 경계를 관측할 수 있다.
                    String line;
                    do {
                        line = input.readLine();
                        assertThat(line != null).as("SMTP DATA terminator reached").isTrue();
                    } while (!line.equals("."));

                    if (outcome == SmtpOutcome.CONNECTION_CLOSED) {
                        return;
                    }
                    reply(output, outcome.reply + " " + SMTP_DIAGNOSTIC);
                    finishTransaction(input, output);
                }
            }
        }

        private static void finishTransaction(BufferedReader input, BufferedWriter output) throws IOException {
            String command = readCommand(input);
            if ("RSET".equals(command)) {
                reply(output, "250 2.0.0 Reset");
                command = readCommand(input);
            }
            if (command != null) {
                assertThat(command).isEqualTo("QUIT");
                reply(output, "221 2.0.0 closing");
            }
        }
    }

    private enum SmtpOutcome {
        ACCEPTED("250 2.0.0"),
        DATA_TEMPORARILY_REJECTED("451 4.3.0"),
        DATA_PERMANENTLY_REJECTED("554 5.7.1"),
        CONNECTION_CLOSED(null),
        RECIPIENT_TEMPORARILY_REJECTED("450 4.2.0", true),
        RECIPIENT_PERMANENTLY_REJECTED("550 5.1.1", true);

        private final String reply;
        private final boolean rejectsRecipient;

        SmtpOutcome(String reply) {
            this(reply, false);
        }

        SmtpOutcome(String reply, boolean rejectsRecipient) {
            this.reply = reply;
            this.rejectsRecipient = rejectsRecipient;
        }
    }

    private static AdminPasswordResetSmtpAdapter adapter(ServerSocket server) {
        var settings = new AdminPasswordResetProperties(true, RESET_URL, LOOPBACK, server.getLocalPort(),
            SMTP_USER, SMTP_PASSWORD, "no-reply@example.com", null);
        return new AdminPasswordResetSmtpAdapter(settings);
    }

    private static void assertSanitizedFailure(MemberException failure) {
        assertThat(failure).isNotNull().hasNoCause();
        assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.ADMIN_PASSWORD_RESET_UNAVAILABLE);
        assertThat(failure.getMessage()).isEqualTo(MemberErrorCode.ADMIN_PASSWORD_RESET_UNAVAILABLE.getMessage());
        assertThat(failure.getSuppressed()).isEmpty();
    }

    private static void assertSanitizedOutput(CapturedOutput output) {
        String plainCredentials = Base64.getEncoder().encodeToString(
            (SMTP_USER + "\0" + SMTP_USER + "\0" + SMTP_PASSWORD).getBytes(StandardCharsets.US_ASCII));
        assertThat(output.getAll()).doesNotContain(RECIPIENT, RESET_TOKEN, SMTP_USER, SMTP_PASSWORD, plainCredentials, SMTP_DIAGNOSTIC);
    }

    private static void assertNoReconnect(ServerSocket server) throws IOException {
        server.setSoTimeout(250);
        assertThatExceptionOfType(SocketTimeoutException.class).isThrownBy(() -> {
            try (Socket retry = server.accept()) {
                throw new AssertionError("한 번의 메일 요청에서 SMTP 연결을 재시도했습니다.");
            }
        });
    }

    private static BufferedReader reader(Socket socket) throws IOException {
        return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
    }

    private static BufferedWriter writer(Socket socket) throws IOException {
        return new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII));
    }

    private static void expectCommand(BufferedReader input, String command) throws IOException {
        assertThat(readCommand(input)).isEqualTo(command);
    }

    private static String readCommand(BufferedReader input) throws IOException {
        String line = input.readLine();
        if (line == null) {
            return null;
        }
        String command = line.split(" ", 2)[0].toUpperCase(Locale.ROOT);
        return switch (command) {
            case "EHLO", "STARTTLS", "AUTH", "MAIL", "RCPT", "DATA", "RSET", "QUIT" -> command;
            default -> "UNEXPECTED";
        };
    }

    private static List<String> serveSmtp(ServerSocket server, boolean offersStartTls) throws IOException {
        List<String> commands = new ArrayList<>();
        try (Socket socket = server.accept()) {
            socket.setSoTimeout(5_000);
            var input = reader(socket);
            var output = writer(socket);
            reply(output, "220 loopback SMTP ready");
            String command;
            while ((command = readCommand(input)) != null) {
                switch (command) {
                    case "EHLO" -> {
                        commands.add(command);
                        if (offersStartTls) {
                            reply(output, "250-loopback", "250-STARTTLS", "250 AUTH PLAIN LOGIN");
                        } else {
                            reply(output, "250-loopback", "250 AUTH PLAIN LOGIN");
                        }
                    }
                    case "STARTTLS" -> {
                        commands.add(command);
                        reply(output, "454 4.7.0 " + SMTP_DIAGNOSTIC);
                    }
                    case "QUIT" -> {
                        commands.add(command);
                        reply(output, "221 2.0.0 closing");
                        return commands;
                    }
                    default -> {
                        commands.add(command);
                        reply(output, "530 5.7.0 STARTTLS required");
                    }
                }
            }
        }
        return commands;
    }

    private static void reply(BufferedWriter output, String... lines) throws IOException {
        for (String line : lines) {
            output.write(line + "\r\n");
        }
        output.flush();
    }
}
