package com.commercefoundry.domainlayer.member.adapter.out.client.mail;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.SignupEmailCodeMailPort;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import com.commercefoundry.global.properties.SignupEmailVerificationProperties;
import java.time.Duration;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Component
public class SignupEmailCodeSmtpAdapter implements SignupEmailCodeMailPort {

    private final JavaMailSender sender;
    private final String from;

    public SignupEmailCodeSmtpAdapter(CustomerPasswordResetProperties settings, SignupEmailVerificationProperties properties) {
        if (properties.enabled()) {
            settings.requireMailTransport();
        }
        from = settings.sender();
        sender = PasswordResetMailSenders.create(settings.smtpHost(), settings.smtpPort(), settings.smtpUsername(), settings.smtpPassword());
    }

    @Override
    public void send(String recipient, String code, Duration validFor) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(recipient);
        message.setSubject("회원가입 이메일 인증 / Verify your email");
        message.setText("""
            회원가입 인증 코드 / Sign-up verification code: %s

            이 코드는 요청한 시점부터 %d분 동안 사용할 수 있습니다. 요청하지 않았다면 이 메일을 무시해 주세요.
            This code expires %d minutes after the request. If you did not request it, you can ignore this email.
            """.formatted(code, validFor.toMinutes(), validFor.toMinutes()));
        try {
            sender.send(message);
        } catch (MailException failure) {
            throw new MemberException(MemberErrorCode.SIGNUP_EMAIL_VERIFICATION_UNAVAILABLE);
        }
    }
}
