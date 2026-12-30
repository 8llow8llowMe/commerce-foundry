package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.ObjectVersion;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

/** #678 D5 비공개 준비 버킷 어댑터. 저장소 요청 방식은 공개 어댑터와 같고 받는 키만 다르다. 확인 주소는 이 버킷의 준비 키에만 서명한다. */
public final class Cafe24StagedImageS3StorageAdapter implements Cafe24StagedImageStoragePort {

    private static final Pattern STAGED_KEY = Pattern.compile(KEY_PREFIX + "[1-9][0-9]{0,18}/[0-9a-f]{64}\\.(jpg|png|webp)");

    private final Cafe24ManagedImageS3StorageAdapter objects;
    private final S3Presigner presigner;
    private final String bucket;

    public Cafe24StagedImageS3StorageAdapter(S3Client client, S3Presigner presigner, String bucket) {
        this.objects = new Cafe24ManagedImageS3StorageAdapter(client, bucket, STAGED_KEY);
        this.presigner = Objects.requireNonNull(presigner);
        this.bucket = bucket;
    }

    @Override
    public Optional<ObjectVersion> head(String key) {
        return objects.head(key);
    }

    @Override
    public void putIfAbsent(String key, byte[] body, String contentType) {
        objects.putIfAbsent(key, body, contentType);
    }

    @Override
    public byte[] read(String key, int maxBytes, String expectedETag) {
        return objects.read(key, maxBytes, expectedETag);
    }

    @Override
    public SignedView signView(String key, String contentType, Duration ttl) {
        if (key == null || !STAGED_KEY.matcher(key).matches() || !Cafe24ManagedImageS3StorageAdapter.hasCanonicalType(key, contentType)) {
            throw new IllegalArgumentException("D5 확인 주소의 키나 이미지 형식이 올바르지 않습니다.");
        }
        if (ttl == null || ttl.getNano() != 0 || !ttl.isPositive() || ttl.compareTo(MAX_VIEW_TTL) > 0) {
            throw new IllegalArgumentException("D5 확인 주소의 유효 시간은 " + MAX_VIEW_TTL.toSeconds() + "초 이하의 정수 초여야 합니다.");
        }
        var object = GetObjectRequest.builder().bucket(bucket).key(key)
            .responseContentType(contentType).responseContentDisposition("attachment").responseCacheControl("private, no-store").build();
        try {
            var signed = presigner.presignGetObject(GetObjectPresignRequest.builder().signatureDuration(ttl).getObjectRequest(object).build());
            // 주소에는 서명 시각이 초 단위로 실린다. 저장소가 실제로 거절하는 시각에 맞춘다.
            return new SignedView(signed.url().toString(), signed.expiration().truncatedTo(ChronoUnit.SECONDS));
        } catch (SdkException failure) {
            // SDK 오류의 원문에는 버킷 · 키 · 주소가 실릴 수 있어 원인을 잇지 않는다.
            throw new IllegalStateException("D5 확인 주소를 만들 수 없습니다.");
        }
    }
}
