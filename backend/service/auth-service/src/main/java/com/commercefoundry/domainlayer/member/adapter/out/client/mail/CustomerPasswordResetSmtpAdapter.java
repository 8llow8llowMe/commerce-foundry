package com.commercefoundry.domainlayer.member.adapter.out.client.mail;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetMailPort;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import java.time.Duration;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** 고객 비밀번호 재설정 메일 (#1879). 수신 주소와 본문을 담을 수 있는 메일 예외 원문은 원인으로도 넘기지 않는다. 브랜드 이름은 공통 코드에 고정하지 않는다. */
@Component
public class CustomerPasswordResetSmtpAdapter implements CustomerPasswordResetMailPort {

    private final JavaMailSender sender;
    private final CustomerPasswordResetProperties properties;

    public CustomerPasswordResetSmtpAdapter(CustomerPasswordResetProperties properties) {
        this.properties = properties;
        this.sender = PasswordResetMailSenders.create(properties.smtpHost(), properties.smtpPort(), properties.smtpUsername(), properties.smtpPassword());
    }

    @Override
    public void send(String recipient, String resetLink, Duration validFor) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(properties.sender());
        message.setTo(recipient);
        message.setSubject("비밀번호 재설정 안내");
        message.setText("아래 링크에서 새 비밀번호를 정해 주세요. 링크는 " + validFor.toMinutes() + "분 동안 한 번만 사용할 수 있습니다.\n\n" + resetLink
            + "\n\n요청하지 않았다면 이 메일을 무시해 주세요. 비밀번호는 바뀌지 않습니다.");
        try {
            sender.send(message);
        } catch (MailException failure) {
            throw new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);
        }
    }
}
