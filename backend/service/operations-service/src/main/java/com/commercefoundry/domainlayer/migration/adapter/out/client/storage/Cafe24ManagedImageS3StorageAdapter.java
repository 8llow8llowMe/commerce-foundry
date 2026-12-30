package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.storage.image.ImageFormat;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** #678 D5 전용 어댑터. 승인한 저장 대상과 전용 클라이언트의 구성 및 수명 관리는 호출자가 맡는다. */
public final class Cafe24ManagedImageS3StorageAdapter implements Cafe24ManagedImageStoragePort {

    private static final Pattern BUCKET_NAME = Pattern.compile("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]");
    private static final Pattern MANAGED_KEY = Pattern.compile(KEY_PREFIX + "[0-9a-f]{64}\\.(jpg|png|webp)");

    private final S3Client client;
    private final String bucket;
    private final Pattern keys;

    public Cafe24ManagedImageS3StorageAdapter(S3Client client, String bucket) {
        this(client, bucket, MANAGED_KEY);
    }

    /** @param keys 이 어댑터가 받는 키 전체의 형식. 맞지 않는 키는 요청을 보내지 않고 거절한다 */
    Cafe24ManagedImageS3StorageAdapter(S3Client client, String bucket, Pattern keys) {
        this.client = Objects.requireNonNull(client);
        this.keys = Objects.requireNonNull(keys);
        if (bucket == null || !BUCKET_NAME.matcher(bucket).matches() || bucket.contains("..")) {
            throw new IllegalArgumentException("D5 저장 대상은 승인된 버킷 이름이어야 합니다.");
        }
        this.bucket = bucket;
    }

    @Override
    public Optional<ObjectVersion> head(String key) {
        requireManagedKey(key);
        try {
            return Optional.of(readMetadata(key));
        } catch (S3Exception failure) {
            if (failure.statusCode() == 404) {
                // SDK는 본문 없는 HEAD 404도 NoSuchKey로 변환하므로 GET에서 실제 오류를 확인한다.
                return resolveHeadMiss(key);
            }
            throw unconfirmed();
        } catch (SdkException failure) {
            throw unconfirmed();
        }
    }

    private ObjectVersion readMetadata(String key) {
        var response = client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build());
        if (!hasUniqueMetadata(response.sdkHttpResponse()) || response.contentLength() == null || response.contentLength() < 0) {
            throw unconfirmed();
        }
        return new ObjectVersion(response.contentLength(), response.contentType(), response.eTag());
    }

    private Optional<ObjectVersion> resolveHeadMiss(String key) {
        var probe = GetObjectRequest.builder().bucket(bucket).key(key).range("bytes=0-0").build();
        try (var stream = client.getObject(probe)) {
            stream.abort();
        } catch (S3Exception failure) {
            if (failure.statusCode() == 404 && "NoSuchKey".equals(errorCode(failure))) {
                return Optional.empty();
            }
            throw unconfirmed();
        } catch (SdkException | IOException failure) {
            throw unconfirmed();
        }
        // 조건 확인 중 객체가 생기면 최신 HEAD를 사용한다.
        try {
            return Optional.of(readMetadata(key));
        } catch (SdkException failure) {
            throw unconfirmed();
        }
    }

    @Override
    public void putIfAbsent(String key, byte[] body, String contentType) {
        requireManagedKey(key);
        if (!hasCanonicalType(key, contentType) || body == null || body.length == 0 || body.length > MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("D5 저장 요청의 이미지 형식이나 크기가 올바르지 않습니다.");
        }
        var request = PutObjectRequest.builder().bucket(bucket).key(key)
            .ifNoneMatch("*").contentType(contentType).contentLength((long) body.length).build();
        try {
            client.putObject(request, RequestBody.fromBytes(body));
        } catch (S3Exception failure) {
            // 409는 생성이 확인되지 않은 경합이다. 상위 호출의 다음 시도는 HEAD부터 다시 시작한다.
            if (failure.statusCode() != 412 || !"PreconditionFailed".equals(errorCode(failure))) {
                throw unconfirmed();
            }
        } catch (SdkException failure) {
            throw unconfirmed();
        }
    }

    @Override
    public byte[] read(String key, int maxBytes, String expectedETag) {
        requireManagedKey(key);
        if (maxBytes <= 0 || maxBytes > MAX_IMAGE_BYTES || !Cafe24ManagedImageStoragePort.isStrongETag(expectedETag)) {
            throw new IllegalArgumentException("D5 저장 읽기는 단일 강한 ETag와 유효한 크기 상한이 필요합니다.");
        }
        var request = GetObjectRequest.builder().bucket(bucket).key(key).ifMatch(expectedETag).build();
        try (var stream = client.getObject(request)) {
            boolean complete = false;
            try {
                var response = stream.response();
                var http = response.sdkHttpResponse();
                Long length = response.contentLength();
                if (http.statusCode() != 200 || !hasUniqueMetadata(http) || response.contentRange() != null
                    || !expectedETag.equals(response.eTag()) || !hasCanonicalType(key, response.contentType())
                    || length == null || length < 1 || length > maxBytes) {
                    throw unconfirmed();
                }
                byte[] bytes = stream.readNBytes(maxBytes + 1);
                if (bytes.length != length) {
                    throw unconfirmed();
                }
                complete = true;
                return bytes;
            } finally {
                if (!complete) {
                    stream.abort();
                }
            }
        } catch (SdkException | IOException failure) {
            throw unconfirmed();
        }
    }

    private void requireManagedKey(String key) {
        if (key == null || !keys.matcher(key).matches()) {
            throw new IllegalArgumentException("D5 관리 키 형식이 올바르지 않습니다.");
        }
    }

    private static String errorCode(S3Exception failure) {
        return failure.awsErrorDetails() == null ? null : failure.awsErrorDetails().errorCode();
    }

    private static boolean hasUniqueMetadata(SdkHttpResponse response) {
        return response.matchingHeaders("ETag").size() == 1
            && response.matchingHeaders("Content-Type").size() == 1
            && response.matchingHeaders("Content-Length").size() == 1;
    }

    private static boolean hasCanonicalType(String key, String contentType) {
        return ImageFormat.ofContentType(contentType)
            .filter(format -> format.contentType().equals(contentType) && key.endsWith("." + format.extension())).isPresent();
    }

    private static IllegalStateException unconfirmed() {
        return new IllegalStateException("D5 관리 객체를 확인할 수 없습니다.");
    }
}
