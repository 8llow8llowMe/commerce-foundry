package com.commercefoundry.global.properties;

import com.commercefoundry.storage.properties.StorageProperties;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("multipart-upload")
public record MultipartUploadProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("false") boolean issueEnabled,
    @DefaultValue("false") boolean scanRequestEnabled,
    @DefaultValue("120s") Duration scanStorageTimeout,
    String endpoint,
    String presignEndpoint,
    String region,
    String bucket,
    String accessKey,
    String secretKey,
    @DefaultValue("838860800") long imageMaxBytes,
    @DefaultValue("1073741824") long videoMaxBytes,
    @DefaultValue("33554432") long partSize,
    @DefaultValue("10m") Duration urlTtl,
    @DefaultValue("24h") Duration sessionTtl,
    @DefaultValue("3") int ownerMaxActiveSessions,
    @DefaultValue("3221225472") long ownerMaxBytes,
    @DefaultValue("21474836480") long environmentMaxBytes,
    @DefaultValue("10") int partIssueLimit,
    @DefaultValue("false") boolean versionedSourceEnabled
) {
    public static final int MAX_PARTS = 128;
    public static final Duration OPERATION_LEASE = Duration.ofSeconds(90);

    public void validate(StorageProperties publicStorage) {
        boolean invalidLimits = partSize < 5L * 1024 * 1024 || partSize > 32L * 1024 * 1024
            || imageMaxBytes < 1 || videoMaxBytes < 1 || Math.max(imageMaxBytes, videoMaxBytes) > partSize * MAX_PARTS
            || ownerMaxActiveSessions < 1 || ownerMaxBytes < Math.max(imageMaxBytes, videoMaxBytes)
            || environmentMaxBytes < ownerMaxBytes || partIssueLimit < 1 || partIssueLimit > 99
            || urlTtl.compareTo(Duration.ofSeconds(10)) < 0 || urlTtl.compareTo(Duration.ofMinutes(10)) > 0
            || sessionTtl.compareTo(urlTtl) < 0 || sessionTtl.compareTo(Duration.ofDays(7)) > 0;
        if (invalidLimits) {
            throw new IllegalArgumentException("Multipart 업로드의 크기, quota, URL 발급 횟수 및 만료 설정을 확인하세요.");
        }
        if (bucket != null && bucket.strip().equals(publicStorage.bucket())) {
            throw new IllegalArgumentException("Multipart 업로드에 전용 격리 버킷을 지정하세요.");
        }
        if (accessKey != null && accessKey.strip().equals(publicStorage.accessKey())) {
            throw new IllegalArgumentException("Multipart 업로드에 전용 저장소 계정을 지정하세요.");
        }
        validateEndpoint(endpoint);
        validateEndpoint(presignEndpoint);
    }

    public StorageProperties storageAt(String address) {
        // 공용 객체 주소가 필요한 기존 StorageProperties 검증을 재사용한다. 호출 경로는 이 주소를 공개 URL로 내보내지 않는다.
        return new StorageProperties(true, address, region, bucket, accessKey, secretKey, address, true, urlTtl,
            Duration.ofSeconds(2), Duration.ofSeconds(4), Duration.ofSeconds(6));
    }

    private static void validateEndpoint(String address) {
        try {
            String path = URI.create(address.strip()).getRawPath();
            if (path != null && !path.isEmpty() && !"/".equals(path)) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new IllegalArgumentException("Multipart 저장소에 경로 없는 HTTPS endpoint를 지정하세요.");
        }
    }

    @Override
    public String toString() {
        return "MultipartUploadProperties[enabled=" + enabled + ", issueEnabled=" + issueEnabled + "]";
    }
}
