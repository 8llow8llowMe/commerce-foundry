package com.commercefoundry.domainlayer.member.adapter.out.client.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import com.commercefoundry.global.properties.CustomerPasswordResetPropertiesTest;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

class CustomerPasswordResetSmtpAdapterTest {

    private static final String RECIPIENT = "customer@example.com";
    private static final String LINK = "https://shop.example.com/password-reset#token=test-only-token";

    private final CustomerPasswordResetProperties properties = CustomerPasswordResetPropertiesTest.enabled();

    @Test
    @DisplayName("전송기는 인증 · STARTTLS 필수 · 서버 인증서 검증 · 입출력 상한이 있다")
    void senderIsHardened() {
        JavaMailSenderImpl sender = (JavaMailSenderImpl) ReflectionTestUtils.getField(new CustomerPasswordResetSmtpAdapter(properties), "sender");

        assertThat(sender).isNotNull();
        assertThat(sender.getHost()).isEqualTo(properties.smtpHost());
        assertThat(sender.getPort()).isEqualTo(properties.smtpPort());
        assertThat(sender.getUsername()).isEqualTo(properties.smtpUsername());
        assertThat(sender.getPassword()).isEqualTo(properties.smtpPassword());
        assertThat(sender.getJavaMailProperties())
            .containsEntry("mail.smtp.auth", "true")
            .containsEntry("mail.smtp.starttls.required", "true")
            .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
            .containsEntry("mail.smtp.connectiontimeout", "3000")
            .containsEntry("mail.smtp.timeout", "5000")
            .containsEntry("mail.smtp.writetimeout", "5000")
            .containsEntry("mail.debug", "false");
    }

    @Test
    @DisplayName("받는 사람 한 명에게 링크와 유효 시간을 보낸다")
    void message() {
        JavaMailSender sender = mock(JavaMailSender.class);

        adapterWith(sender).send(RECIPIENT, LINK, Duration.ofMinutes(30));

        ArgumentCaptor<SimpleMailMessage> captured = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(captured.capture());
        SimpleMailMessage message = captured.getValue();
        assertThat(message.getFrom()).isEqualTo(properties.sender());
        assertThat(message.getTo()).containsExactly(RECIPIENT);
        assertThat(message.getCc()).isNull();
        assertThat(message.getBcc()).isNull();
        assertThat(message.getSubject()).isEqualTo("비밀번호 재설정 안내");
        assertThat(message.getText()).contains(LINK, "30분 동안 한 번만", "요청하지 않았다면").doesNotContain(RECIPIENT, properties.smtpPassword());
    }

    @Test
    @DisplayName("메일 예외는 원인 없는 AUTH_068 이 된다 — 수신 주소 · 토큰 원문이 스택에도 남지 않는다")
    void failureHidesOriginal() {
        JavaMailSender sender = mock(JavaMailSender.class);
        String raw = RECIPIENT + " " + LINK;
        doThrow(new MailSendException(raw, new IllegalStateException(raw))).when(sender).send(any(SimpleMailMessage.class));

        MemberException failure = catchThrowableOfType(MemberException.class, () -> adapterWith(sender).send(RECIPIENT, LINK, Duration.ofMinutes(30)));

        assertThat(failure).isNotNull().hasNoCause().hasNoSuppressedExceptions();
        assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);
        StringWriter trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace));
        assertThat(trace.toString()).doesNotContain(RECIPIENT, "test-only-token");
    }

    private CustomerPasswordResetSmtpAdapter adapterWith(JavaMailSender sender) {
        CustomerPasswordResetSmtpAdapter adapter = new CustomerPasswordResetSmtpAdapter(properties);
        ReflectionTestUtils.setField(adapter, "sender", sender);
        return adapter;
    }
}
