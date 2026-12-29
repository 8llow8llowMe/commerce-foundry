package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("multipart-upload.quarantine-retention")
public record MultipartUploadRetentionProperties(
    @DefaultValue("24h") Duration ready,
    @DefaultValue("7d") Duration rejected
) {
    public static final String ENABLED = "multipart-upload.quarantine-retention.enabled";

    public MultipartUploadRetentionProperties {
        validate(ready);
        validate(rejected);
    }

    private static void validate(Duration duration) {
        if (duration.compareTo(Duration.ofMinutes(5)) < 0 || duration.compareTo(Duration.ofDays(90)) > 0) {
            throw new IllegalArgumentException("멀티파트 격리 원본 보존 기간은 5분 이상 90일 이하여야 합니다.");
        }
    }
}
