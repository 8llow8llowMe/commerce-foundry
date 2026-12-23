package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageStagingProcessor;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.storage.config.StoragePropertiesConfig;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.s3.S3Client;

/** 실제 application.yml 의 기본값 위에서 켜고 끈다. 접속값은 모두 합성이고 연결하지 않는다. */
class Cafe24DetailImageStorageConfigTest {

    private static final String PREFIX = Cafe24DetailImageProperties.PREFIX + ".";
    private static final String SECRET = "synthetic-secret-value";

    private final ApplicationContextRunner defaults = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(Cafe24DetailImageStorageConfig.class, StoragePropertiesConfig.class, Cafe24DetailImageStagingProcessor.class);
    private final ApplicationContextRunner enabled = defaults.withPropertyValues(
        "STORAGE_ENABLED=true",
        "CAFE24_DETAIL_IMAGE_ENABLED=true",
        "CAFE24_DETAIL_IMAGE_ALLOWED_HOSTS=images.example.com, cdn.example.com",
        "CAFE24_DETAIL_IMAGE_MEDIA_BASE_URL=https://media.example.com",
        "CAFE24_DETAIL_IMAGE_STORAGE_ENDPOINT=https://storage.example.com",
        "CAFE24_DETAIL_IMAGE_STORAGE_REGION=auto",
        "CAFE24_DETAIL_IMAGE_STORAGE_BUCKET=detail-fixture",
        "CAFE24_DETAIL_IMAGE_STORAGE_ACCESS_KEY=synthetic-access",
        "CAFE24_DETAIL_IMAGE_STORAGE_SECRET_KEY=" + SECRET);

    @ParameterizedTest
    @ValueSource(strings = {"", "CAFE24_DETAIL_IMAGE_ENABLED=", "CAFE24_DETAIL_IMAGE_ENABLED=false"})
    void startsWithoutStorageBeansByDefaultAndWhenDisabled(String property) {
        defaults.withPropertyValues(property.isEmpty() ? new String[0] : new String[]{property}).run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(S3Client.class).doesNotHaveBean(Cafe24ManagedImageStoragePort.class);
            assertThat(context.getBean(Cafe24DetailImageProperties.class).enabled()).isFalse();
        });
    }

    @Test
    void createsATimeLimitedDedicatedClientWhenEnabled() {
        enabled.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(Cafe24ManagedImageStoragePort.class);
            var client = context.getBean(Cafe24DetailImageStorageConfig.S3_CLIENT, S3Client.class);
            var override = client.serviceClientConfiguration().overrideConfiguration();
            assertThat(override.apiCallTimeout()).contains(Duration.ofSeconds(6));
            assertThat(override.retryStrategy().orElseThrow().maxAttempts()).isOne();
            var properties = context.getBean(Cafe24DetailImageProperties.class);
            assertThat(properties.allowedHosts()).containsExactly("images.example.com", "cdn.example.com");
            assertThat(properties.toString() + properties.storage()).doesNotContain(SECRET, "synthetic-access", "example.com");
        });
    }

    @ParameterizedTest
    @CsvSource({
        "STORAGE_ENABLED, 작업 결과 저장소(storage.enabled)",
        "CAFE24_DETAIL_IMAGE_ALLOWED_HOSTS, allowed-hosts",
        "CAFE24_DETAIL_IMAGE_MEDIA_BASE_URL, media-base-url",
        "CAFE24_DETAIL_IMAGE_STORAGE_ENDPOINT, storage.endpoint",
        "CAFE24_DETAIL_IMAGE_STORAGE_REGION, storage.region",
        "CAFE24_DETAIL_IMAGE_STORAGE_BUCKET, storage.bucket",
        "CAFE24_DETAIL_IMAGE_STORAGE_ACCESS_KEY, storage.access-key",
        "CAFE24_DETAIL_IMAGE_STORAGE_SECRET_KEY, storage.secret-key"
    })
    void refusesToStartWhenARequiredValueIsMissingAndNamesOnlyTheProperty(String variable, String property) {
        enabled.withPropertyValues(variable + "=").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().isInstanceOf(IllegalStateException.class).hasMessageContaining(property);
            assertThat(context.getStartupFailure()).hasStackTraceContaining(Cafe24DetailImageProperties.PREFIX);
            assertThat(messages(context.getStartupFailure())).doesNotContain(SECRET, "synthetic-access");
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        max-sources=21                      | max-run-duration
        max-sources=0                       | max-sources
        max-sources=61                      | max-sources
        call-timeout=5m                     | max-run-duration
        dns-timeout=0s                      | timeout
        storage.api-call-timeout=           | timeout
        storage.endpoint=http://example.com | storage.endpoint
        """)
    void refusesToStartOutsideTheTimeBudgetOrRanges(String property, String message) {
        enabled.withPropertyValues(PREFIX + property).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining(message);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "allowed-hosts=https://images.example.com", "media-base-url=http://media.example.com", "storage.bucket=Bad_Bucket",
        // 조건은 true 만 켜짐으로 보고 Boolean 변환은 on 도 켜짐으로 본다. 어긋나면 조용히 꺼진 채 뜨지 않게 한다.
        "enabled=on"
    })
    void revealsMalformedHostsMediaAddressAndBucketAtStartup(String property) {
        enabled.withPropertyValues(PREFIX + property).run(context -> assertThat(context).hasFailed());
    }

    private static String messages(Throwable failure) {
        var messages = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            messages.append(current.getMessage()).append('\n');
        }
        return messages.toString();
    }
}
