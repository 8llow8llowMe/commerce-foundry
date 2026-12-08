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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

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
            var settings = new AdminPasswordResetProperties(true, RESET_URL, LOOPBACK, server.getLocalPort(),
                SMTP_USER, SMTP_PASSWORD, "no-reply@example.com", null);

            var failure = catchThrowableOfType(
                () -> new AdminPasswordResetSmtpAdapter(settings).send(RECIPIENT, LINK), MemberException.class);

            assertThat(failure).isNotNull().hasNoCause();
            assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.ADMIN_PASSWORD_RESET_UNAVAILABLE);
            assertThat(failure.getMessage()).isEqualTo(MemberErrorCode.ADMIN_PASSWORD_RESET_UNAVAILABLE.getMessage());
            assertThat(failure.getSuppressed()).isEmpty();
            // QUIT은 연결 정리 명령이다. 나머지 전송 기록에는 인증·수신자·메일 본문 명령이 없어야 한다.
            assertThat(commands.get(6, TimeUnit.SECONDS).stream().filter(command -> !command.equals("QUIT")).toList())
                .containsExactlyElementsOf(offersStartTls ? List.of("EHLO", "STARTTLS") : List.of("EHLO"));
            assertThat(output.getAll()).doesNotContain(RECIPIENT, RESET_TOKEN, SMTP_USER, SMTP_PASSWORD, SMTP_DIAGNOSTIC);

            server.setSoTimeout(250);
            assertThatExceptionOfType(SocketTimeoutException.class).isThrownBy(() -> {
                try (Socket retry = server.accept()) {
                    throw new AssertionError("한 번의 메일 요청에서 SMTP 연결을 재시도했습니다.");
                }
            });
        }
    }

    private static List<String> serveSmtp(ServerSocket server, boolean offersStartTls) throws IOException {
        List<String> commands = new ArrayList<>();
        try (Socket socket = server.accept()) {
            socket.setSoTimeout(5_000);
            var input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            var output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII));
            reply(output, "220 loopback SMTP ready");
            String line;
            while ((line = input.readLine()) != null) {
                // 명령 이름만 보관하여 인자나 메시지 본문을 기록하지 않는다.
                String command = line.split(" ", 2)[0].toUpperCase(Locale.ROOT);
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
                        commands.add("UNEXPECTED");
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
