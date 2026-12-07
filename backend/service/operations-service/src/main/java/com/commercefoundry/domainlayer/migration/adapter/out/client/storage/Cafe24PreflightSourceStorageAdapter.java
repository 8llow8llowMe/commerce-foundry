package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24PreflightSourcePort;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.StorageException;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 신뢰된 배치 주체가 운영자별 비공개 위치에 준비한 파일만 읽는다. 객체 경로는 요청에서 받지 않는다. */
@Component
public class Cafe24PreflightSourceStorageAdapter implements Cafe24PreflightSourcePort {

    private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9_-]{1,64}(/[A-Za-z0-9_-]{1,64})*");

    private final ObjectStorageClient storage;
    private final String prefix;

    public Cafe24PreflightSourceStorageAdapter(
        ObjectStorageClient storage,
        @Value("${operations.migration.cafe24-preflight.input-prefix:}") String prefix
    ) {
        this.storage = storage;
        this.prefix = prefix;
    }

    @Override
    public Optional<Metadata> head(long memberId, UUID sourceId) {
        String key = key(memberId, sourceId, MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE);
        try {
            return storage.head(key).map(value -> new Metadata(value.contentLength(), value.eTag()));
        } catch (StorageException exception) {
            throw failure(exception);
        }
    }

    @Override
    public byte[] read(long memberId, UUID sourceId, int maxBytes, String expectedETag) {
        String key = key(memberId, sourceId, MigrationErrorCode.SOURCE_STORAGE_REJECTED);
        try {
            return storage.read(key, maxBytes, expectedETag);
        } catch (StorageException exception) {
            throw failure(exception);
        }
    }

    @Override
    public void requireConfigured() {
        requireConfigured(MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE);
    }

    private void requireConfigured(MigrationErrorCode invalidPrefix) {
        if (prefix.length() > 128 || !PREFIX.matcher(prefix).matches()) {
            throw new MigrationException(invalidPrefix);
        }
    }

    private String key(long memberId, UUID sourceId, MigrationErrorCode invalidPrefix) {
        requireConfigured(invalidPrefix);
        return prefix + "/" + memberId + "/" + sourceId + ".csv";
    }

    private static MigrationException failure(StorageException exception) {
        MigrationErrorCode errorCode = switch (exception.reason()) {
            case NOT_FOUND -> MigrationErrorCode.SOURCE_NOT_FOUND;
            case CHANGED -> MigrationErrorCode.SOURCE_CHANGED;
            case TOO_LARGE -> MigrationErrorCode.SOURCE_SIZE_INVALID;
            case UNAVAILABLE -> MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE;
            case DISABLED, ACCESS_DENIED, REJECTED -> MigrationErrorCode.SOURCE_STORAGE_REJECTED;
        };
        // SDK 원인에 객체 경로나 자격 증명이 들어갈 수 있다.
        return new MigrationException(errorCode);
    }
}
