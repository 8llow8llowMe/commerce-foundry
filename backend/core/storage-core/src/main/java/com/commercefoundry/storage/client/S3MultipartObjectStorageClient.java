package com.commercefoundry.storage.client;

import com.commercefoundry.storage.client.StorageException.Operation;
import com.commercefoundry.storage.client.StorageException.Reason;
import com.commercefoundry.storage.properties.StorageProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketVersioningStatus;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.GetBucketVersioningRequest;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

final class S3MultipartObjectStorageClient implements MultipartObjectStorageClient {

    // 서비스가 서명하는 part 수와 키당 생성 시도 횟수에 비해 충분한 페이지 예산이다.
    // 비정상적으로 결과가 커지면 일부 결과를 근거로 상태를 변경하지 않는다.
    private static final int MAX_PAGES = 3;

    private final S3Client client;
    private final S3Presigner presigner;
    private final String bucket;

    S3MultipartObjectStorageClient(StorageProperties internal, StorageProperties browser) {
        this.bucket = internal.bucket();
        this.presigner = S3CompatibleObjectStorageClient.presigner(browser);
        try {
            // Create 는 멱등하지 않다. 응답이 유실되면 호출자가 동일 키의 업로드 목록을 확인한다.
            this.client = S3CompatibleObjectStorageClient.s3Client(internal, 1);
        } catch (RuntimeException exception) {
            presigner.close();
            throw exception;
        }
    }

    @Override
    public boolean isBucketVersioningEnabled() {
        return request(Operation.MULTIPART_CHECK_VERSIONING,
            () -> client.getBucketVersioning(GetBucketVersioningRequest.builder().bucket(bucket).build()).status()
                == BucketVersioningStatus.ENABLED);
    }

    @Override
    public String create(String key, String contentType) {
        String uploadId = request(Operation.MULTIPART_CREATE, () -> client.createMultipartUpload(builder ->
            builder.bucket(bucket).key(key).contentType(contentType).checksumAlgorithm(ChecksumAlgorithm.SHA256)).uploadId());
        if (uploadId == null || uploadId.isBlank()) {
            throw new StorageException(Reason.UNAVAILABLE, Operation.MULTIPART_CREATE);
        }
        return uploadId;
    }

    @Override
    public List<String> findUploads(String key) {
        return request(Operation.MULTIPART_FIND, () -> {
            var request = ListMultipartUploadsRequest.builder().bucket(bucket).prefix(key).build();
            var uploads = new ArrayList<String>();
            var pages = client.listMultipartUploadsPaginator(request).iterator();
            for (int count = 0; pages.hasNext(); count++) {
                enforcePageLimit(Operation.MULTIPART_FIND, count);
                pages.next().uploads().stream().filter(upload -> key.equals(upload.key()))
                    .forEach(upload -> uploads.add(upload.uploadId()));
            }
            return List.copyOf(uploads);
        });
    }

    @Override
    public PresignedUpload presignPart(String key, String uploadId, int partNumber, long contentLength, String checksumSha256, Duration ttl) {
        return request(Operation.MULTIPART_PRESIGN, () -> {
            var signed = presigner.presignUploadPart(builder -> builder.signatureDuration(ttl)
                .uploadPartRequest(part -> part.bucket(bucket).key(key).uploadId(uploadId).partNumber(partNumber)
                    .contentLength(contentLength).checksumSHA256(checksumSha256)));
            return new PresignedUpload(signed.url().toExternalForm(), PresignedUpload.METHOD_PUT,
                S3CompatibleObjectStorageClient.requestHeaders(signed.signedHeaders()), signed.expiration());
        });
    }

    @Override
    public List<Part> listParts(String key, String uploadId) {
        return request(Operation.MULTIPART_LIST_PARTS, () -> {
            var request = ListPartsRequest.builder().bucket(bucket).key(key).uploadId(uploadId).build();
            var parts = new ArrayList<Part>();
            var pages = client.listPartsPaginator(request).iterator();
            for (int count = 0; pages.hasNext(); count++) {
                enforcePageLimit(Operation.MULTIPART_LIST_PARTS, count);
                pages.next().parts().forEach(part -> parts.add(new Part(part.partNumber(), part.size(), part.eTag(), part.checksumSHA256())));
            }
            return List.copyOf(parts);
        });
    }

    @Override
    public Completion complete(String key, String uploadId, List<Part> parts) {
        var completed = CompletedMultipartUpload.builder().parts(parts.stream().map(part ->
            CompletedPart.builder().partNumber(part.number()).eTag(part.etag()).checksumSHA256(part.checksumSha256()).build()).toList()).build();
        var response = request(Operation.MULTIPART_COMPLETE, () -> client.completeMultipartUpload(builder ->
            builder.bucket(bucket).key(key).uploadId(uploadId).multipartUpload(completed)));
        return new Completion(response.versionId(), response.eTag());
    }

    @Override
    public Optional<Head> head(String key) {
        return head(key, null);
    }

    @Override
    public Optional<Head> head(String key, String versionId) {
        try {
            var head = request(Operation.HEAD, () -> client.headObject(builder -> builder.bucket(bucket).key(key).versionId(versionId)));
            return Optional.of(new Head(head.contentLength(), head.contentType(), head.versionId(), head.eTag()));
        } catch (StorageException exception) {
            if (exception.reason() == Reason.NOT_FOUND) {
                return Optional.empty();
            }
            throw exception;
        }
    }

    @Override
    public void abort(String key, String uploadId) {
        request(Operation.MULTIPART_ABORT, () -> {
            try {
                return client.abortMultipartUpload(builder -> builder.bucket(bucket).key(key).uploadId(uploadId));
            } catch (NoSuchUploadException exception) {
                return null;
            }
        });
    }

    @Override
    public void close() {
        try {
            presigner.close();
        } finally {
            client.close();
        }
    }

    private static void enforcePageLimit(Operation operation, int pages) {
        if (pages >= MAX_PAGES) {
            throw new StorageException(Reason.UNAVAILABLE, operation);
        }
    }

    private static <T> T request(Operation operation, Supplier<T> action) {
        try {
            return action.get();
        } catch (SdkException exception) {
            // SDK 호출의 원인 메시지에는 격리 키나 presigned URL이 포함될 수 있다.
            throw new StorageException(S3CompatibleObjectStorageClient.reasonOf(exception), operation);
        }
    }
}
