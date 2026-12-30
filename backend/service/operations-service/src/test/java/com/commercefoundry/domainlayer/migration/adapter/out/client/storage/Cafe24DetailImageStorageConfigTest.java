package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImagePromotionProcessor;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageStagingProcessor;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.storage.config.StoragePropertiesConfig;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** 실제 application.yml 의 기본값 위에서 켜고 끈다. 접속값은 모두 합성이고 연결하지 않는다. */
class Cafe24DetailImageStorageConfigTest {

    private static final String PREFIX = Cafe24DetailImageProperties.PREFIX + ".";
    private static final String SECRET = "synthetic-secret-value";
    private static final String STAGING_SECRET = "synthetic-staging-secret-value";
    private static final String[] PRIVATE_VALUES = {SECRET, STAGING_SECRET, "synthetic-access", "synthetic-staging-access", "detail-fixture", "staging-fixture",
        "storage.example.com", "staging.example.com"};

    private final ApplicationContextRunner defaults = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(Cafe24DetailImageStorageConfig.class, StoragePropertiesConfig.class, Cafe24DetailImageStagingProcessor.class,
            Cafe24DetailImagePromotionProcessor.class);
    private final ApplicationContextRunner enabled = defaults.withPropertyValues(
        "STORAGE_ENABLED=true",
        "CAFE24_DETAIL_IMAGE_ENABLED=true",
        "CAFE24_DETAIL_IMAGE_ALLOWED_HOSTS=images.example.com, cdn.example.com",
        "CAFE24_DETAIL_IMAGE_MEDIA_BASE_URL=https://media.example.com",
        "CAFE24_DETAIL_IMAGE_STORAGE_ENDPOINT=https://storage.example.com",
        "CAFE24_DETAIL_IMAGE_STORAGE_REGION=auto",
        "CAFE24_DETAIL_IMAGE_STORAGE_BUCKET=detail-fixture",
        "CAFE24_DETAIL_IMAGE_STORAGE_ACCESS_KEY=synthetic-access",
        "CAFE24_DETAIL_IMAGE_STORAGE_SECRET_KEY=" + SECRET,
        "CAFE24_DETAIL_IMAGE_STAGING_STORAGE_ENDPOINT=https://staging.example.com",
        "CAFE24_DETAIL_IMAGE_STAGING_STORAGE_REGION=auto",
        "CAFE24_DETAIL_IMAGE_STAGING_STORAGE_BUCKET=staging-fixture",
        "CAFE24_DETAIL_IMAGE_STAGING_STORAGE_ACCESS_KEY=synthetic-staging-access",
        "CAFE24_DETAIL_IMAGE_STAGING_STORAGE_SECRET_KEY=" + STAGING_SECRET);

    @ParameterizedTest
    @ValueSource(strings = {"", "CAFE24_DETAIL_IMAGE_ENABLED=", "CAFE24_DETAIL_IMAGE_ENABLED=false"})
    void startsWithoutStorageBeansByDefaultAndWhenDisabled(String property) {
        defaults.withPropertyValues(property.isEmpty() ? new String[0] : new String[]{property}).run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(S3Client.class).doesNotHaveBean(Cafe24ManagedImageStoragePort.class)
                .doesNotHaveBean(Cafe24StagedImageStoragePort.class).doesNotHaveBean(S3Presigner.class);
            assertThat(context.getBean(Cafe24DetailImageProperties.class).enabled()).isFalse();
        });
    }

    @Test
    void createsSeparateTimeLimitedClientsForStagingAndPublishedStorage() {
        enabled.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(Cafe24ManagedImageStoragePort.class).hasSingleBean(Cafe24StagedImageStoragePort.class);
            var published = context.getBean(Cafe24DetailImageStorageConfig.S3_CLIENT, S3Client.class);
            var staging = context.getBean(Cafe24DetailImageStorageConfig.STAGING_S3_CLIENT, S3Client.class);
            assertThat(published.serviceClientConfiguration().endpointOverride()).contains(URI.create("https://storage.example.com"));
            assertThat(staging.serviceClientConfiguration().endpointOverride()).contains(URI.create("https://staging.example.com"));
            for (S3Client client : new S3Client[]{published, staging}) {
                var override = client.serviceClientConfiguration().overrideConfiguration();
                assertThat(override.apiCallTimeout()).contains(Duration.ofSeconds(6));
                assertThat(override.retryStrategy().orElseThrow().maxAttempts()).isOne();
            }
            var properties = context.getBean(Cafe24DetailImageProperties.class);
            assertThat(properties.allowedHosts()).containsExactly("images.example.com", "cdn.example.com");
            assertThat(properties.applyMaxRunDuration()).isEqualTo(Duration.ofMinutes(50));
        });
    }

    /** 공개 버킷 접속으로 서명하거나, 다른 기능이 이 서명기를 타입으로 주입받는 일이 없어야 한다. */
    @Test
    void signsViewsOnlyWithTheStagingConnection() {
        enabled.withBean(OtherFeature.class).run(context -> {
            assertThat(context).hasNotFailed();
            var url = URI.create(context.getBean(Cafe24StagedImageStoragePort.class)
                .signView("cafe24-detail-image-staging/42/" + "0".repeat(64) + ".png", "image/png", Duration.ofSeconds(60)).url());
            assertThat(url.getHost()).isEqualTo("staging.example.com");
            assertThat(url.getPath()).startsWith("/staging-fixture/cafe24-detail-image-staging/42/");
            assertThat(url.getQuery()).contains("X-Amz-Credential=synthetic-staging-access/").doesNotContain(SECRET, STAGING_SECRET);
            assertThat(context.getBean(OtherFeature.class).presigner()).isNull();
            assertThat(context.getBeanFactory().getBeanDefinition(Cafe24DetailImageStorageConfig.STAGING_S3_PRESIGNER).getDestroyMethodName()).isEqualTo("close");
        });
    }

    @Test
    void neverPrintsStagingSecretsBucketsOrEndpoints() {
        enabled.run(context -> {
            var properties = context.getBean(Cafe24DetailImageProperties.class);
            assertThat(properties.toString() + properties.storage() + properties.stagingStorage()).doesNotContain(PRIVATE_VALUES).doesNotContain("example.com");
        });
        // 여러 검사가 한꺼번에 실패해도 프로퍼티 이름만 나온다.
        enabled.withPropertyValues("CAFE24_DETAIL_IMAGE_STAGING_STORAGE_BUCKET=detail-fixture", PREFIX + "staging-storage.endpoint=http://staging.example.com",
            PREFIX + "staging-retention=30d", PREFIX + "max-sources=61").run(context -> {
                assertThat(context).hasFailed();
                assertThat(messages(context.getStartupFailure())).contains("staging-storage.bucket", "staging-storage.endpoint", "staging-retention", "max-sources")
                    .doesNotContain(PRIVATE_VALUES);
            });
    }

    @Test
    void keepsStagedImagesUsableFor72HoursFromTheStagedTime() {
        enabled.run(context -> {
            var properties = context.getBean(Cafe24DetailImageProperties.class);
            var stagedAt = Instant.parse("2026-12-03T03:00:00Z");
            assertThat(properties.stagingExpired(stagedAt, stagedAt)).isFalse();
            assertThat(properties.stagingExpired(stagedAt, Instant.parse("2026-12-06T02:59:59Z"))).isFalse();
            assertThat(properties.stagingExpired(stagedAt, Instant.parse("2026-12-06T03:00:00Z"))).isTrue();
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
            assertThat(messages(context.getStartupFailure())).doesNotContain(PRIVATE_VALUES);
        });
    }

    @ParameterizedTest
    @CsvSource({"ENDPOINT, endpoint", "REGION, region", "BUCKET, bucket", "ACCESS_KEY, access-key", "SECRET_KEY, secret-key"})
    void refusesToStartWhenAStagingValueIsMissingAndNamesOnlyTheProperty(String variable, String property) {
        enabled.withPropertyValues("CAFE24_DETAIL_IMAGE_STAGING_STORAGE_" + variable + "=").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().isInstanceOf(IllegalStateException.class)
                .hasMessage(Cafe24DetailImageProperties.PREFIX + " 설정을 확인해 주세요 — staging-storage." + property + " 가 비었습니다");
            assertThat(messages(context.getStartupFailure())).doesNotContain(PRIVATE_VALUES);
        });
    }

    /** endpoint 는 별칭이나 포트 표기만 달라도 다르게 보이므로 이름만으로 거절한다. */
    @ParameterizedTest
    @ValueSource(strings = {"https://storage.example.com", "https://staging.example.com"})
    void refusesToStartWhenTheStagingBucketIsThePublishedBucket(String stagingEndpoint) {
        enabled.withPropertyValues("CAFE24_DETAIL_IMAGE_STAGING_STORAGE_ENDPOINT=" + stagingEndpoint,
            "CAFE24_DETAIL_IMAGE_STAGING_STORAGE_BUCKET= detail-fixture ").run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("staging-storage.bucket");
                assertThat(messages(context.getStartupFailure())).doesNotContain(PRIVATE_VALUES);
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
        storage.endpoint=https://storage.example.com/other | storage.endpoint
        """)
    void refusesToStartOutsideTheTimeBudgetOrRanges(String property, String message) {
        assertRefused(property, message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        apply-max-run-duration=46m                  | 최악 승격 시간이 apply-max-run-duration
        apply-max-run-duration=                     | timeout
        storage.api-call-timeout=7s                 | 최악 승격 시간이 apply-max-run-duration
        staging-storage.api-call-timeout=7s         | 최악 승격 시간이 apply-max-run-duration
        staging-storage.api-call-timeout=7s         | 최악 시간이 max-run-duration
        staging-storage.api-call-timeout=           | timeout
        staging-storage.connect-timeout=0s          | timeout
        staging-storage.endpoint=http://example.com | staging-storage.endpoint
        staging-storage.endpoint=https://storage.example.com/detail-fixture | staging-storage.endpoint
        staging-retention=59m                       | staging-retention
        staging-retention=337h                      | staging-retention
        staging-retention=                          | staging-retention
        """)
    void refusesToStartOutsideThePromotionTimeBudgetOrRetentionRange(String property, String message) {
        assertRefused(property, message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"apply-max-run-duration=47m", "staging-retention=1h", "staging-retention=14d"})
    void startsAtTheEdgeOfThePromotionTimeBudgetAndRetentionRange(String property) {
        enabled.withPropertyValues(PREFIX + property).run(context -> assertThat(context).hasNotFailed());
    }

    /** 확인 주소에 access key ID 가 실리므로 공개 버킷의 키를 준비 버킷에 같이 쓰지 못하게 한다. */
    @Test
    void refusesToStartWhenTheStagingKeyIsThePublishedKey() {
        enabled.withPropertyValues("CAFE24_DETAIL_IMAGE_STAGING_STORAGE_ACCESS_KEY=synthetic-access").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("staging-storage.access-key");
            assertThat(messages(context.getStartupFailure())).doesNotContain(PRIVATE_VALUES);
        });
    }

    /** 결과 파일에는 원본 주소가 들어간다. */
    @Test
    void refusesToStartWhenResultFilesWouldLandInThePublishedBucket() {
        enabled.withPropertyValues("STORAGE_BUCKET=detail-fixture").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("작업 결과 저장소의 버킷");
            assertThat(messages(context.getStartupFailure())).doesNotContain(PRIVATE_VALUES);
        });
    }

    private void assertRefused(String property, String message) {
        enabled.withPropertyValues(PREFIX + property).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining(message);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "allowed-hosts=https://images.example.com", "media-base-url=http://media.example.com", "storage.bucket=Bad_Bucket", "staging-storage.bucket=Bad_Bucket",
        // 조건은 true 만 켜짐으로 보고 Boolean 변환은 on 도 켜짐으로 본다. 어긋나면 조용히 꺼진 채 뜨지 않게 한다.
        "enabled=on"
    })
    void revealsMalformedHostsMediaAddressAndBucketAtStartup(String property) {
        enabled.withPropertyValues(PREFIX + property).run(context -> assertThat(context).hasFailed());
    }

    /** 서명기를 이름 없이 타입으로만 받는 다른 기능. */
    record OtherFeature(S3Presigner presigner) {

        @Autowired
        OtherFeature(ObjectProvider<S3Presigner> presigner) {
            this(presigner.getIfAvailable());
        }
    }

    private static String messages(Throwable failure) {
        var messages = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            messages.append(current.getMessage()).append('\n');
        }
        return messages.toString();
    }
}
