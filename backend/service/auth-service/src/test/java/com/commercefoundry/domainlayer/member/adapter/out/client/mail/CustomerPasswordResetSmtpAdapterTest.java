package com.commercefoundry.domainlayer.member.adapter.out.client.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import com.commercefoundry.global.properties.CustomerPasswordResetPropertiesTest;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
    @DisplayName("받는 사람 한 명에게 링크와 유효 시간을 보내고, 소셜 연결이 모두 해제된다는 안내를 링크보다 먼저 싣는다 (#1894)")
    void message() {
        SimpleMailMessage message = sent(adapter -> adapter.send(RECIPIENT, LINK, Duration.ofMinutes(30)));

        assertThat(message.getSubject()).isEqualTo("비밀번호 재설정 안내");
        assertThat(message.getText()).isEqualTo("""
            아래 링크에서 새 비밀번호를 정해 주세요. 링크는 30분 동안 한 번만 사용할 수 있습니다.

            비밀번호를 바꾸면 이 계정에 연결된 카카오 · 네이버 로그인이 모두 해제됩니다. 새 비밀번호로 로그인한 뒤 다시 연결할 수 있습니다.

            https://shop.example.com/password-reset#token=test-only-token

            요청하지 않았다면 이 메일을 무시해 주세요. 비밀번호와 간편 로그인 연결은 바뀌지 않습니다.""");
        assertThat(message.getText().indexOf("모두 해제됩니다")).isPositive().isLessThan(message.getText().indexOf(LINK));
        assertThat(message.getText()).doesNotContain(RECIPIENT, properties.smtpPassword());
    }

    @Test
    @DisplayName("소셜 전용 계정에는 가입한 제공자 이름으로 간편 로그인을 안내한다 — 링크 · 토큰 · 수신 주소가 없다 (#1894)")
    void socialLoginNotice() {
        SimpleMailMessage message = sent(adapter -> adapter.sendSocialLoginNotice(RECIPIENT, List.of(SocialProvider.KAKAO)));

        assertThat(message.getSubject()).isEqualTo("간편 로그인 계정 안내");
        assertThat(message.getText()).isEqualTo("""
            이 이메일로 가입한 계정은 카카오 간편 로그인 전용 계정이라 비밀번호가 없습니다. 비밀번호 재설정 링크는 보내지 않습니다.

            로그인 화면에서 카카오 로그인을 이용해 주세요. 해당 간편 로그인 계정을 쓸 수 없게 되었다면 고객센터로 문의해 주세요.

            요청하지 않았다면 이 메일을 무시해 주세요.""");
        assertThat(message.getText()).doesNotContain("http", "token", RECIPIENT, "네이버", properties.smtpPassword());

        assertThat(sent(adapter -> adapter.sendSocialLoginNotice(RECIPIENT, List.of())).getText())
            .contains("간편 로그인 전용 계정", "가입할 때 사용한 간편 로그인을 이용해").doesNotContain("카카오", "네이버");
        assertThat(sent(adapter -> adapter.sendSocialLoginNotice(RECIPIENT, List.of(SocialProvider.KAKAO, SocialProvider.NAVER))).getText())
            .contains("카카오 · 네이버 로그인을 이용해");
    }

    private SimpleMailMessage sent(Consumer<CustomerPasswordResetSmtpAdapter> call) {
        JavaMailSender sender = mock(JavaMailSender.class);
        call.accept(adapterWith(sender));
        ArgumentCaptor<SimpleMailMessage> captured = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(captured.capture());
        SimpleMailMessage message = captured.getValue();
        assertThat(message.getFrom()).isEqualTo(properties.sender());
        assertThat(message.getTo()).containsExactly(RECIPIENT);
        assertThat(message.getCc()).isNull();
        assertThat(message.getBcc()).isNull();
        return message;
    }

    @Test
    @DisplayName("메일 예외는 원인 없는 AUTH_068 이 된다 — 수신 주소 · 토큰 원문이 스택에도 남지 않는다")
    void failureHidesOriginal() {
        JavaMailSender sender = mock(JavaMailSender.class);
        String raw = RECIPIENT + " " + LINK;
        doThrow(new MailSendException(raw, new IllegalStateException(raw))).when(sender).send(any(SimpleMailMessage.class));

        List<ThrowingCallable> calls = List.of(() -> adapterWith(sender).send(RECIPIENT, LINK, Duration.ofMinutes(30)),
            () -> adapterWith(sender).sendSocialLoginNotice(RECIPIENT, List.of(SocialProvider.KAKAO)));
        assertThat(calls).allSatisfy(call -> {
            MemberException failure = catchThrowableOfType(MemberException.class, call);
            assertThat(failure).isNotNull().hasNoCause().hasNoSuppressedExceptions();
            assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);
            StringWriter trace = new StringWriter();
            failure.printStackTrace(new PrintWriter(trace));
            assertThat(trace.toString()).doesNotContain(RECIPIENT, "test-only-token");
        });
    }

    private CustomerPasswordResetSmtpAdapter adapterWith(JavaMailSender sender) {
        CustomerPasswordResetSmtpAdapter adapter = new CustomerPasswordResetSmtpAdapter(properties);
        ReflectionTestUtils.setField(adapter, "sender", sender);
        return adapter;
    }
}
