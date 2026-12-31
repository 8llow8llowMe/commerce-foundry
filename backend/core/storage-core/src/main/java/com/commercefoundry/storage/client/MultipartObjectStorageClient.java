package com.commercefoundry.storage.client;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** 전용 버킷에 multipart 조각을 쓰고 조립한다. 일반 PUT, 읽기 주소 발급 및 공개 기능을 제공하지 않는다. */
public interface MultipartObjectStorageClient extends AutoCloseable {

    boolean isBucketVersioningEnabled();

    String create(String key, String contentType);

    List<String> findUploads(String key);

    PresignedUpload presignPart(String key, String uploadId, int partNumber, long contentLength, String checksumSha256, Duration ttl);

    List<Part> listParts(String key, String uploadId);

    Completion complete(String key, String uploadId, List<Part> parts);

    Optional<Head> head(String key);

    Optional<Head> head(String key, String versionId);

    void abort(String key, String uploadId);

    @Override
    void close();

    record Part(int number, long size, String etag, String checksumSha256) {
    }

    record Completion(String versionId, String etag) {
    }

    record Head(long size, String contentType, String versionId, String etag) {
        public Head(long size, String contentType) {
            this(size, contentType, null, null);
        }
    }
}
