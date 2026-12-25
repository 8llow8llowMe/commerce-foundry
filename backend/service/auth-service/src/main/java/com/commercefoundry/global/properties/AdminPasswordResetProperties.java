package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** SMTP 자격은 Vault에서 주입한다. 기능이 켜졌을 때 필수 설정과 HTTPS 주소를 검증한다. */
@ConfigurationProperties("auth.admin-password-reset")
public record AdminPasswordResetProperties(boolean enabled, String resetUrl, String smtpHost, int smtpPort,
    String smtpUsername, String smtpPassword, String sender, Duration tokenTtl) {

    public AdminPasswordResetProperties {
        tokenTtl = tokenTtl == null ? Duration.ofMinutes(15) : tokenTtl;
        if (tokenTtl.compareTo(Duration.ofMinutes(1)) < 0 || tokenTtl.compareTo(Duration.ofMinutes(30)) > 0) {
            throw PasswordResetMailSettings.invalid();
        }
        if (enabled) {
            PasswordResetMailSettings.require(resetUrl, smtpHost, smtpPort, smtpUsername, smtpPassword, sender);
        }
    }

    @Override
    public String toString() { return "AdminPasswordResetProperties[enabled=" + enabled + "]"; }
}
