package com.commercefoundry.domainlayer.member.adapter.out.client.mail;

import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/** 운영자(#589) · 고객(#1879) 재설정 메일이 같이 쓰는 인증 SMTP(SES 호환) 전송기. 인증 · STARTTLS · 서버 인증서 검증을 끌 수 없고 모든 입출력에 상한이 있다. */
final class PasswordResetMailSenders {

    private PasswordResetMailSenders() {
    }

    static JavaMailSender create(String host, int port, String username, String password) {
        JavaMailSenderImpl smtp = new JavaMailSenderImpl();
        smtp.setHost(host);
        smtp.setPort(port);
        smtp.setUsername(username);
        smtp.setPassword(password);
        smtp.setDefaultEncoding("UTF-8");
        var settings = smtp.getJavaMailProperties();
        settings.setProperty("mail.smtp.auth", "true");
        settings.setProperty("mail.smtp.starttls.enable", "true");
        settings.setProperty("mail.smtp.starttls.required", "true");
        settings.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        settings.setProperty("mail.smtp.connectiontimeout", "3000");
        settings.setProperty("mail.smtp.timeout", "5000");
        settings.setProperty("mail.smtp.writetimeout", "5000");
        settings.setProperty("mail.debug", "false");
        return smtp;
    }
}
