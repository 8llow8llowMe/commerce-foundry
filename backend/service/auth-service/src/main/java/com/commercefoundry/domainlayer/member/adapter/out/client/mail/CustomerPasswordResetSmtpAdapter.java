package com.commercefoundry.domainlayer.member.adapter.out.client.mail;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetMailPort;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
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

    /** 해제 안내는 연결 유무와 관계없이 언제나 싣는다 — 메일을 보낸 뒤 연결이 생겨도 맞고, 조회가 늘지 않는다. */
    @Override
    public void send(String recipient, String resetLink, Duration validFor) {
        deliver(recipient, "비밀번호 재설정 안내", """
            아래 링크에서 새 비밀번호를 정해 주세요. 링크는 %d분 동안 한 번만 사용할 수 있습니다.

            비밀번호를 바꾸면 이 계정에 연결된 %s 로그인이 모두 해제됩니다. 새 비밀번호로 로그인한 뒤 다시 연결할 수 있습니다.

            %s

            요청하지 않았다면 이 메일을 무시해 주세요. 비밀번호와 간편 로그인 연결은 바뀌지 않습니다."""
            .formatted(validFor.toMinutes(), displayNames(List.of(SocialProvider.values())), resetLink));
    }

    @Override
    public void sendSocialLoginNotice(String recipient, List<SocialProvider> providers) {
        String account = providers.isEmpty() ? "간편 로그인" : displayNames(providers) + " 간편 로그인";
        String login = providers.isEmpty() ? "가입할 때 사용한 간편 로그인" : displayNames(providers) + " 로그인";
        deliver(recipient, "간편 로그인 계정 안내", """
            이 이메일로 가입한 계정은 %s 전용 계정이라 비밀번호가 없습니다. 비밀번호 재설정 링크는 보내지 않습니다.

            로그인 화면에서 %s을 이용해 주세요. 해당 간편 로그인 계정을 쓸 수 없게 되었다면 고객센터로 문의해 주세요.

            요청하지 않았다면 이 메일을 무시해 주세요."""
            .formatted(account, login));
    }

    private static String displayNames(List<SocialProvider> providers) {
        return providers.stream().map(CustomerPasswordResetSmtpAdapter::displayName).collect(Collectors.joining(" · "));
    }

    /** 제공자를 더하면 여기서 컴파일이 깨져 메일 문안이 함께 바뀐다. */
    private static String displayName(SocialProvider provider) {
        return switch (provider) {
            case KAKAO -> "카카오";
            case NAVER -> "네이버";
        };
    }

    private void deliver(String recipient, String subject, String text) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(properties.sender());
        message.setTo(recipient);
        message.setSubject(subject);
        message.setText(text);
        try {
            sender.send(message);
        } catch (MailException failure) {
            throw new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);
        }
    }
}
