package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.ObjectVersion;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import java.util.Optional;
import java.util.regex.Pattern;
import software.amazon.awssdk.services.s3.S3Client;

/** #678 D5 비공개 준비 버킷 어댑터. 요청 방식은 공개 어댑터와 같고 받는 키만 다르다. */
public final class Cafe24StagedImageS3StorageAdapter implements Cafe24StagedImageStoragePort {

    private static final Pattern STAGED_KEY = Pattern.compile(KEY_PREFIX + "[1-9][0-9]{0,18}/[0-9a-f]{64}\\.(jpg|png|webp)");

    private final Cafe24ManagedImageS3StorageAdapter objects;

    public Cafe24StagedImageS3StorageAdapter(S3Client client, String bucket) {
        this.objects = new Cafe24ManagedImageS3StorageAdapter(client, bucket, STAGED_KEY);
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
}
