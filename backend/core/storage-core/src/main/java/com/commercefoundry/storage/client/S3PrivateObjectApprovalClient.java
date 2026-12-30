package com.commercefoundry.storage.client;

import com.commercefoundry.storage.client.StorageException.Operation;
import com.commercefoundry.storage.client.StorageException.Reason;
import com.commercefoundry.storage.properties.StorageProperties;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.GetBucketVersioningRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectTaggingRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.S3Exception;

final class S3PrivateObjectApprovalClient implements PrivateObjectApprovalClient {
    private static final int READ_BUFFER_BYTES = 64 * 1024;
    private static final String SOURCE_VERSION_METADATA = "quarantine-source-version-id";

    private final S3Client client;
    private final String bucket;
    private final Duration timeout;

    S3PrivateObjectApprovalClient(StorageProperties properties) {
        this(S3CompatibleObjectStorageClient.s3Client(properties, 1), properties.bucket(), properties.apiCallTimeout());
    }

    S3PrivateObjectApprovalClient(S3Client client, String bucket, Duration timeout) {
        this.client = client;
        this.bucket = bucket;
        this.timeout = timeout;
    }

    @Override
    public Optional<VerifiedObject> approve(String sourceKey, String destinationKey, long bytes, String contentType, String contentSha256,
                                            SourceVersion sourceVersion) {
        ObjectKeys.requireValid(sourceKey);
        ObjectKeys.requireValid(destinationKey);
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            var approved = findDestination(destinationKey);
            if (approved.isEmpty()) {
                checkDeadline(deadline);
                var source = head(sourceKey, sourceVersion == null ? null : sourceVersion.versionId());
                boolean sourceMatches = matches(source.contentLength(), source.contentType(), bytes, contentType);
                if (sourceVersion != null && (!sourceVersion.versionId().equals(source.versionId())
                    || !sourceVersion.etag().equals(source.eTag()) || !sourceMatches)) {
                    throw new StorageException(Reason.UNAVAILABLE, Operation.VERIFY_COPY);
                }
                if (!sourceMatches) {
                    return Optional.empty();
                }
                checkDeadline(deadline);
                // 완료 응답을 잃으면 다음 시도에서 목적지를 그대로 검증한다. 확인한 원본 버전과 ETag로 복사 대상을 제한한다.
                var copy = CopyObjectRequest.builder().sourceBucket(bucket).sourceKey(sourceKey).sourceVersionId(version(source.versionId()))
                    .copySourceIfMatch(requireEtag(source.eTag())).destinationBucket(bucket).destinationKey(destinationKey).ifNoneMatch("*")
                    .metadataDirective(MetadataDirective.REPLACE).contentType(contentType).cacheControl("private, no-store");
                if (sourceVersion != null) {
                    copy.metadata(Map.of(SOURCE_VERSION_METADATA, sourceVersion.versionId()));
                }
                client.copyObject(copy.build());
                checkDeadline(deadline);
                approved = Optional.of(head(destinationKey));
            }
            var destination = approved.orElseThrow();
            if (sourceVersion != null && !sourceVersion.versionId().equals(destination.metadata().get(SOURCE_VERSION_METADATA))) {
                throw new StorageException(Reason.UNAVAILABLE, Operation.VERIFY_COPY);
            }
            return verify(destinationKey, destination, bytes, contentType, contentSha256, deadline);
        } catch (SdkException exception) {
            // SDK 원문에는 버킷·키·요청 정보가 포함될 수 있다.
            throw new StorageException(S3CompatibleObjectStorageClient.reasonOf(exception), Operation.VERIFY_COPY);
        }
    }

    @Override
    public boolean confirmQuarantineRelease(String sourceKey, String approvedKey, long bytes, String contentType, Optional<ApprovalEvidence> evidence) {
        ObjectKeys.requireValid(sourceKey);
        ObjectKeys.requireValid(approvedKey);
        if (sourceKey.equals(approvedKey)) {
            throw new IllegalArgumentException("격리 원본과 승인본의 키가 같을 수 없습니다.");
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            if (!unversioned()) {
                return false;
            }
            checkDeadline(deadline);
            if (!quarantineKeyAbsent(sourceKey)) {
                return false;
            }
            checkDeadline(deadline);
            return safeToRelease(approvedKey, bytes, contentType, evidence, deadline) && confirmedErased(sourceKey, deadline);
        } catch (SdkException exception) {
            throw new StorageException(S3CompatibleObjectStorageClient.reasonOf(exception), Operation.VERIFY_QUARANTINE_RELEASE);
        }
    }

    private boolean unversioned() {
        return client.getBucketVersioning(GetBucketVersioningRequest.builder().bucket(bucket).build()).statusAsString() == null;
    }

    private boolean confirmedErased(String key, long deadline) {
        checkDeadline(deadline);
        if (!quarantineKeyAbsent(key)) {
            return false;
        }
        checkDeadline(deadline);
        return unversioned();
    }

    private boolean quarantineKeyAbsent(String key) {
        try {
            // MinIO HEAD는 만료를 큐에 넣고 실제 객체 삭제 전에 404를 반환할 수 있다.
            client.getObjectTagging(GetObjectTaggingRequest.builder().bucket(bucket).key(key).build());
            return false;
        } catch (S3Exception exception) {
            var details = exception.awsErrorDetails();
            if (exception.statusCode() == 404 && details != null && "NoSuchKey".equals(details.errorCode())) {
                return true;
            }
            throw exception;
        }
    }

    private boolean safeToRelease(String key, long bytes, String contentType, Optional<ApprovalEvidence> evidence, long deadline) {
        var approved = findDestination(key);
        if (evidence.isEmpty()) {
            return approved.isEmpty();
        }
        if (approved.isEmpty()) {
            return false;
        }
        var proof = evidence.orElseThrow();
        var head = approved.orElseThrow();
        return proof.sha256() != null && proof.etag() != null && proof.etag().equals(head.eTag()) && Objects.equals(proof.versionId(), version(head.versionId()))
            && verify(key, head, bytes, contentType, proof.sha256(), deadline).isPresent();
    }

    private Optional<HeadObjectResponse> findDestination(String key) {
        try {
            return Optional.of(head(key));
        } catch (SdkException exception) {
            if (S3CompatibleObjectStorageClient.reasonOf(exception) == Reason.NOT_FOUND) {
                return Optional.empty();
            }
            throw exception;
        }
    }

    private HeadObjectResponse head(String key) {
        return head(key, null);
    }

    private HeadObjectResponse head(String key, String versionId) {
        return client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).versionId(versionId).build());
    }

    private Optional<VerifiedObject> verify(String key, HeadObjectResponse head, long bytes, String contentType, String contentSha256, long deadline) {
        if (!matches(head.contentLength(), head.contentType(), bytes, contentType)) {
            return Optional.empty();
        }
        checkDeadline(deadline);
        String etag = requireEtag(head.eTag());
        String versionId = version(head.versionId());
        var request = GetObjectRequest.builder().bucket(bucket).key(key).ifMatch(etag).versionId(versionId).build();
        try (var stream = client.getObject(request)) {
            boolean consumed = false;
            try {
                if (!matches(stream.response().contentLength(), stream.response().contentType(), bytes, contentType)
                    || !etag.equals(stream.response().eTag()) || !Objects.equals(versionId, version(stream.response().versionId()))) {
                    return Optional.empty();
                }

                var digest = sha256();
                byte[] buffer = new byte[READ_BUFFER_BYTES];
                long count = 0;
                for (int read; (read = stream.read(buffer)) != -1; ) {
                    checkDeadline(deadline);
                    count += read;
                    if (count > bytes) {
                        return Optional.empty();
                    }
                    digest.update(buffer, 0, read);
                }
                consumed = true;
                checkDeadline(deadline);
                if (count != bytes) {
                    throw new StorageException(Reason.UNAVAILABLE, Operation.VERIFY_COPY);
                }
                String actual = HexFormat.of().formatHex(digest.digest());
                return actual.equals(contentSha256) ? Optional.of(new VerifiedObject(etag, versionId)) : Optional.empty();
            } finally {
                if (!consumed) {
                    stream.abort();
                }
            }
        } catch (IOException exception) {
            throw new StorageException(Reason.UNAVAILABLE, Operation.VERIFY_COPY);
        }
    }

    private static boolean matches(Long actualBytes, String actualType, long bytes, String contentType) {
        return actualBytes != null && actualBytes == bytes && contentType.equals(actualType);
    }

    private static String requireEtag(String etag) {
        if (etag == null || etag.isBlank() || etag.length() > 256) {
            throw new StorageException(Reason.UNAVAILABLE, Operation.VERIFY_COPY);
        }
        return etag;
    }

    private static String version(String versionId) {
        return "null".equals(versionId) ? null : versionId;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
        }
    }

    private static void checkDeadline(long deadline) {
        if (System.nanoTime() - deadline >= 0) {
            throw new StorageException(Reason.UNAVAILABLE, Operation.VERIFY_COPY);
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
