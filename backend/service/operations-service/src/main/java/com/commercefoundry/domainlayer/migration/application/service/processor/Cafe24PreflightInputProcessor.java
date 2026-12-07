package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24PreflightSourcePort;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightJobPayload.Snapshot;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class Cafe24PreflightInputProcessor {

    static final int MAX_BYTES = 1024 * 1024;
    private static final Duration INPUT_RETENTION = Duration.ofHours(24);

    private final Cafe24PreflightSourcePort source;
    private final Clock clock;

    void requireConfigured() {
        source.requireConfigured();
    }

    UUID parseSourceId(String value) {
        try {
            UUID sourceId = UUID.fromString(value);
            if (sourceId.toString().equals(value) && sourceId.version() == 7 && sourceId.variant() == 2) {
                return sourceId;
            }
        } catch (IllegalArgumentException | NullPointerException ignored) {
            // 입력 값이나 파서 오류를 보고하지 않는다.
        }
        throw new MigrationException(MigrationErrorCode.SOURCE_ID_INVALID);
    }

    void requireFresh(UUID sourceId) {
        Instant now = clock.instant();
        Instant createdAt = Instant.ofEpochMilli(sourceId.getMostSignificantBits() >>> 16);
        if (createdAt.isAfter(now)) {
            throw new MigrationException(MigrationErrorCode.SOURCE_ID_INVALID);
        }
        if (!now.isBefore(createdAt.plus(INPUT_RETENTION))) {
            throw new MigrationException(MigrationErrorCode.SOURCE_EXPIRED);
        }
    }

    Snapshot inspect(long memberId, UUID sourceId) {
        var metadata = source.head(memberId, sourceId)
            .orElseThrow(() -> new MigrationException(MigrationErrorCode.SOURCE_NOT_FOUND));
        requireSnapshot(metadata.contentLength(), metadata.eTag(), MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE);
        return new Snapshot(sourceId, metadata.contentLength(), metadata.eTag());
    }

    void requireReadable(Snapshot snapshot) {
        requireFresh(parseSourceId(snapshot.sourceId().toString()));
        requireSnapshot(snapshot.contentLength(), snapshot.eTag(), MigrationErrorCode.REGISTER_UNAVAILABLE);
    }

    byte[] load(long memberId, Snapshot snapshot) {
        byte[] bytes = source.read(memberId, snapshot.sourceId(), MAX_BYTES, snapshot.eTag());
        if (bytes.length != snapshot.contentLength()) {
            throw new MigrationException(MigrationErrorCode.SOURCE_CHANGED);
        }
        return bytes;
    }

    private static void requireSnapshot(long length, String eTag, MigrationErrorCode invalidTag) {
        if (length < 1 || length > MAX_BYTES) {
            throw new MigrationException(MigrationErrorCode.SOURCE_SIZE_INVALID);
        }
        if (eTag == null || eTag.length() < 3 || eTag.length() > 128 || !eTag.startsWith("\"") || !eTag.endsWith("\"")
            || eTag.substring(1, eTag.length() - 1).chars().anyMatch(value -> value <= 0x20 || value > 0x7e || value == '"')) {
            throw new MigrationException(invalidTag);
        }
    }
}
