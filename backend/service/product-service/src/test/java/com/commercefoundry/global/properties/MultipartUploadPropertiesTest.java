package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.storage.properties.StorageProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class MultipartUploadPropertiesTest {

    @Test
    void whitespaceCannotHideUseOfPublicBucketOrPrincipal() {
        var publicStorage = properties("normal-public", "public-key").storageAt("https://storage.example");

        assertThatThrownBy(() -> properties("  normal-public  ", "private-key").validate(publicStorage))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("격리 버킷");

        assertThatThrownBy(() -> properties("quarantine-dev", "  public-key  ").validate(publicStorage))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("전용 저장소 계정");

        assertThatCode(() -> properties("quarantine-dev", "private-key").validate(publicStorage)).doesNotThrowAnyException();
    }

    @Test
    void storagePropertiesKeepCredentialsOutOfLogs() {
        StorageProperties publicStorage = properties("normal-public", "public-key").storageAt("https://storage.example");
        var quarantine = properties("quarantine-dev", "private-key");
        assertThatCode(() -> quarantine.validate(publicStorage)).doesNotThrowAnyException();
        assertThat(quarantine.toString()).doesNotContain("private-key", "test-secret");
    }

    private static MultipartUploadProperties properties(String bucket, String accessKey) {
        return new MultipartUploadProperties(true, true, false, Duration.ofSeconds(120), "https://minio-internal.example", "https://upload.example", "us-east-1", bucket,
            accessKey, "test-secret", 838860800L, 1073741824L, 33554432L, Duration.ofMinutes(10), Duration.ofHours(24), 3,
            3221225472L, 21474836480L, 10, false);
    }
}
