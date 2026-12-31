package com.commercefoundry.domainlayer.multipartupload.adapter.out.storage;

import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode;
import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadException;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadStoragePort;
import com.commercefoundry.storage.client.MultipartObjectStorageClient;
import com.commercefoundry.storage.client.StorageException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MultipartUploadStorageAdapter implements MultipartUploadStoragePort {
    private final ObjectProvider<MultipartObjectStorageClient> clients;

    @Override
    public boolean isBucketVersioningEnabled() {
        return request(() -> client().isBucketVersioningEnabled());
    }

    @Override
    public String create(String key, String contentType) {
        return request(() -> client().create(key, contentType));
    }

    @Override
    public List<String> findUploads(String key) {
        return request(() -> client().findUploads(key));
    }

    @Override
    public Ticket presignPart(String key, String uploadId, int number, long size, String checksumSha256, Duration ttl) {
        var ticket = request(() -> client().presignPart(key, uploadId, number, size, checksumSha256, ttl));
        return new Ticket(ticket.uploadUrl(), ticket.method(), ticket.headers(), ticket.expiresAt());
    }

    @Override
    public List<Part> listParts(String key, String uploadId) {
        return request(() -> client().listParts(key, uploadId)).stream()
            .map(part -> new Part(part.number(), part.size(), part.etag(), part.checksumSha256())).toList();
    }

    @Override
    public Completion complete(String key, String uploadId, List<Part> parts) {
        var completed = parts.stream().map(part ->
            new MultipartObjectStorageClient.Part(part.number(), part.size(), part.etag(), part.checksumSha256())).toList();
        var response = request(() -> client().complete(key, uploadId, completed));
        return new Completion(response.versionId(), response.etag());
    }

    @Override
    public Optional<Head> head(String key) {
        return request(() -> client().head(key)).map(MultipartUploadStorageAdapter::toHead);
    }

    @Override
    public Optional<Head> head(String key, String versionId) {
        return request(() -> client().head(key, versionId)).map(MultipartUploadStorageAdapter::toHead);
    }

    private static Head toHead(MultipartObjectStorageClient.Head head) {
        return new Head(head.size(), head.contentType(), head.versionId(), head.etag());
    }

    @Override
    public void abort(String key, String uploadId) {
        request(() -> {
            client().abort(key, uploadId);
            return null;
        });
    }

    private MultipartObjectStorageClient client() {
        var client = clients.getIfAvailable();
        if (client == null) {
            throw new MultipartUploadException(MultipartUploadErrorCode.DISABLED);
        }
        return client;
    }

    private static <T> T request(Supplier<T> supplier) {
        try {
            return supplier.get();
        } catch (StorageException exception) {
            throw new MultipartUploadException(MultipartUploadErrorCode.STORAGE, exception);
        }
    }
}
