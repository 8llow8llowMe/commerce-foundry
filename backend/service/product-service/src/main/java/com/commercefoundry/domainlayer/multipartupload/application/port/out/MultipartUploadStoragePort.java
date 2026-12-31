package com.commercefoundry.domainlayer.multipartupload.application.port.out;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface MultipartUploadStoragePort {

    boolean isBucketVersioningEnabled();

    String create(String key, String contentType);

    List<String> findUploads(String key);

    Ticket presignPart(String key, String uploadId, int number, long size, String checksumSha256, Duration ttl);

    List<Part> listParts(String key, String uploadId);

    Completion complete(String key, String uploadId, List<Part> parts);

    Optional<Head> head(String key);

    Optional<Head> head(String key, String versionId);

    void abort(String key, String uploadId);

    record Ticket(String uploadUrl, String method, Map<String, String> headers, Instant expiresAt) {

        @Override
        public String toString() {
            return "Ticket[method=" + method + ", expiresAt=" + expiresAt + "]";
        }
    }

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
