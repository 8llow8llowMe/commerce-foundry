package com.commercefoundry.domainlayer.multipartupload.application.service.processor;

import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.CHECKSUM_CHANGED;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.DISABLED;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.IDEMPOTENCY;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.NOT_FOUND;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.PARTS_MISMATCH;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.PART_ISSUE_LIMIT;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.PROCESSING;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.QUOTA;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.SIZE;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.STATE;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.STORAGE;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.CANCELED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.CANCELING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.COMPLETING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.CREATING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.EXPIRED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.UPLOADED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.UPLOADING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.entity.MultipartUploadSessionEntity;
import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadPartCommand;
import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode;
import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadException;
import com.commercefoundry.domainlayer.multipartupload.application.model.MultipartUploadInfo;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadScanEventPort;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadSessionPort;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadStoragePort;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadStoragePort.Completion;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadStoragePort.Head;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadStoragePort.Part;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadStoragePort.Ticket;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus;
import com.commercefoundry.global.properties.MultipartUploadProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MultipartUploadProcessorTest {
    private static final long MIB = 1024 * 1024;
    private static final long PART_SIZE = 32 * MIB;
    private static final String CHECKSUM = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String OTHER_CHECKSUM = Base64.getEncoder().encodeToString(new byte[] {
        1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
    });

    private final Clock clock = mock(Clock.class);
    private final MultipartUploadStoragePort storage = mock(MultipartUploadStoragePort.class);
    private final MultipartUploadScanEventPort scanEvents = mock(MultipartUploadScanEventPort.class);
    private final MemorySessions sessions = new MemorySessions();
    private Instant now = Instant.parse("2026-01-01T12:00:00Z");
    private MultipartUploadProcessor processor;

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenAnswer(invocation -> now);
        when(storage.isBucketVersioningEnabled()).thenReturn(true);
        when(storage.findUploads(anyString())).thenReturn(List.of());
        when(storage.create(anyString(), anyString())).thenReturn("upload-id");
        when(storage.presignPart(anyString(), anyString(), anyInt(), anyLong(), anyString(), any()))
            .thenAnswer(invocation -> new Ticket("https://upload.example/part?signature", "PUT",
                Map.of("x-amz-checksum-sha256", invocation.getArgument(4)), now.plus(invocation.getArgument(5, Duration.class))));
        processor = configuredProcessor(true, true, 3, 20 * 1024 * MIB);
    }

    @Test
    void typeSpecificLimitsAndOwnerIdempotency() {
        UUID key = UUID.randomUUID();
        var image = processor.create(1, key.toString(), "image/jpeg", 800 * MIB);
        assertThat(image.created()).isTrue();
        assertThat(image.info().partCount()).isEqualTo(25);
        assertThat(processor.create(1, key.toString(), "image/jpeg", 800 * MIB)).satisfies(replay -> {
            assertThat(replay.created()).isFalse();
            assertThat(replay.info()).isEqualTo(image.info());
        });
        expect(IDEMPOTENCY, () -> processor.create(1, key.toString(), "image/png", 800 * MIB));
        expect(NOT_FOUND, () -> processor.get(2, image.info().sessionId()));
        expect(SIZE, () -> create(1, "image/webp", 800 * MIB + 1));
        expect(SIZE, () -> create(1, "video/mp4", 1024 * MIB + 1));
        assertThat(create(1, "video/mp4", 1024 * MIB).partCount()).isEqualTo(32);
        verify(storage, times(2)).create(anyString(), anyString());
        verify(storage, never()).isBucketVersioningEnabled();
    }

    @Test
    void newVersionedReservationRequiresScanDispatchAndActiveBucketVersioning() {
        String key = UUID.randomUUID().toString();
        processor = configuredProcessor(true, true, false, 3, 20 * 1024 * MIB, true);
        expect(STORAGE, () -> processor.create(1, key, "image/png", 12));
        verify(storage, never()).isBucketVersioningEnabled();

        processor = configuredProcessor(true, true, true, 3, 20 * 1024 * MIB, true);
        when(storage.isBucketVersioningEnabled()).thenReturn(false).thenThrow(new MultipartUploadException(STORAGE));

        expect(STORAGE, () -> processor.create(1, key, "image/png", 12));
        expect(STORAGE, () -> processor.create(1, key, "image/png", 12));

        assertThat(sessions.values).isEmpty();
        assertThat(sessions.ownerActiveBytes(1)).isZero();
        assertThat(sessions.environmentReservedBytes()).isZero();
        assertThat(sessions.ownerActiveSessions(1)).isZero();
        verify(storage, never()).create(anyString(), anyString());
        verify(storage, never()).findUploads(anyString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anotherRequestCanReserveTheSameKeyWhileTheFirstChecksVersioning(boolean verificationFails) {
        processor = configuredProcessor(true, true, true, 3, 20 * 1024 * MIB, true);
        String key = UUID.randomUUID().toString();
        var concurrent = new AtomicReference<MultipartUploadProcessor.Creation>();
        when(storage.isBucketVersioningEnabled()).thenAnswer(invocation -> {
            assertThat(sessions.values).isEmpty();
            concurrent.set(processor.create(1, key, "image/png", 12));
            if (verificationFails) {
                throw new MultipartUploadException(STORAGE);
            }
            return true;
        }).thenReturn(true);

        var replay = processor.create(1, key, "image/png", 12);

        assertThat(concurrent.get().created()).isTrue();
        assertThat(replay.created()).isFalse();
        assertThat(replay.info()).isEqualTo(concurrent.get().info());
        assertThat(sessions.values).hasSize(1);
        assertThat(sessions.environmentReservedBytes()).isEqualTo(12);
        verify(storage, times(1)).create(anyString(), eq("image/png"));
    }

    @Test
    void freshVersionedReservationRechecksQuotaAfterVersioningLookup() {
        processor = configuredProcessor(true, true, true, 3, 12, true);
        String key = UUID.randomUUID().toString();
        when(storage.isBucketVersioningEnabled()).thenAnswer(invocation -> {
            assertThat(create(2, "image/png", 12).status()).isEqualTo(UPLOADING);
            return true;
        }).thenReturn(true);

        expect(QUOTA, () -> processor.create(1, key, "image/png", 12));

        assertThat(sessions.values).hasSize(1);
        assertThat(sessions.ownerActiveBytes(1)).isZero();
        assertThat(sessions.environmentReservedBytes()).isEqualTo(12);
        verify(storage, times(1)).create(anyString(), eq("image/png"));
    }

    @Test
    void missingCreateResponseRecoversExactUploadWithoutCreatingAgain() {
        String key = UUID.randomUUID().toString();
        when(storage.create(anyString(), anyString())).thenThrow(new MultipartUploadException(STORAGE));
        expect(STORAGE, () -> processor.create(1, key, "image/png", 12));
        expect(PROCESSING, () -> processor.create(1, key, "image/png", 12));

        now = now.plusSeconds(91);
        String expectedObjectKey = sessions.values.values().iterator().next().objectKey();
        when(storage.findUploads(expectedObjectKey)).thenReturn(List.of("recovered-id"));
        assertThat(processor.create(1, key, "image/png", 12).info().status()).isEqualTo(UPLOADING);
        assertThat(sessions.values.values().iterator().next().getUploadId()).isEqualTo("recovered-id");
        verify(storage, times(1)).create(anyString(), anyString());
    }

    @Test
    void lateVersionedCreationCannotBeReissuedOrReleaseQuotaWhileItsUploadIdIsUnknown() {
        processor = configuredProcessor(true, true, true, 3, 20 * 1024 * MIB, true);
        String key = UUID.randomUUID().toString();
        when(storage.create(anyString(), eq("image/png"))).thenAnswer(invocation -> {
            var session = sessions.values.values().iterator().next();
            verify(storage, never()).findUploads(session.objectKey());

            UUID originalToken = session.getLeaseToken();
            now = session.getLeaseUntil().plusSeconds(1);
            expect(STORAGE, () -> processor.create(1, key, "image/png", 12));
            var restarted = sessions.values.get(session.getId());
            assertThat(restarted.getLeaseToken()).isNotEqualTo(originalToken);
            assertThat(restarted.getLeaseUntil()).isAfter(now);
            return "late-upload-id";
        });

        expect(PROCESSING, () -> processor.create(1, key, "image/png", 12));
        var session = sessions.values.values().iterator().next();
        assertThat(session.getUploadId()).isNull();

        now = session.getExpiresAt();
        expect(STORAGE, () -> processor.cancel(1, session.getId()));
        processor.cleanupExpired();

        assertThat(sessions.values.get(session.getId()).getStatus()).isEqualTo(CREATING);
        assertThat(sessions.ownerActiveBytes(1)).isEqualTo(12);
        assertThat(sessions.environmentReservedBytes()).isEqualTo(12);
        assertThat(sessions.ownerActiveSessions(1)).isEqualTo(1);
        verify(storage, times(1)).create(anyString(), anyString());
        verify(storage, times(1)).findUploads(anyString());
        verify(storage, never()).abort(anyString(), anyString());
    }

    @Test
    void versionedCreationAdoptsOnlyTheExistingUploadAfterLosingTheFirstResponse() {
        processor = configuredProcessor(true, true, true, 3, 20 * 1024 * MIB, true);
        String key = UUID.randomUUID().toString();
        when(storage.create(anyString(), anyString())).thenThrow(new MultipartUploadException(STORAGE));

        expect(STORAGE, () -> processor.create(1, key, "image/png", 12));
        var session = sessions.values.values().iterator().next();
        now = session.getLeaseUntil().plusSeconds(1);
        when(storage.findUploads(session.objectKey())).thenReturn(List.of("recovered-id"));
        when(storage.isBucketVersioningEnabled()).thenThrow(new MultipartUploadException(STORAGE));

        var recovered = processor.create(1, key, "image/png", 12);
        processor = configuredProcessor(true, true, false, 3, 20 * 1024 * MIB, true);
        var existing = processor.create(1, key, "image/png", 12);

        assertThat(recovered.created()).isFalse();
        assertThat(recovered.info().status()).isEqualTo(UPLOADING);
        assertThat(existing.info()).isEqualTo(recovered.info());
        assertThat(sessions.values.get(session.getId()).getUploadId()).isEqualTo("recovered-id");
        verify(storage, times(1)).isBucketVersioningEnabled();
        verify(storage, times(1)).create(session.objectKey(), "image/png");
        verify(storage, never()).abort(anyString(), anyString());
    }

    @Test
    void duplicateVersionedUploadsCannotBeAdoptedOrAbortedByAReservationReplay() {
        processor = configuredProcessor(true, true, true, 3, 20 * 1024 * MIB, true);
        String key = UUID.randomUUID().toString();
        when(storage.create(anyString(), anyString())).thenThrow(new MultipartUploadException(STORAGE));

        expect(STORAGE, () -> processor.create(1, key, "image/png", 12));
        var session = sessions.values.values().iterator().next();
        now = session.getLeaseUntil().plusSeconds(1);
        when(storage.findUploads(session.objectKey())).thenReturn(List.of("first", "second"));

        expect(STORAGE, () -> processor.create(1, key, "image/png", 12));

        assertThat(sessions.values.get(session.getId()).getStatus()).isEqualTo(CREATING);
        assertThat(sessions.values.get(session.getId()).getUploadId()).isNull();
        verify(storage, times(1)).create(session.objectKey(), "image/png");
        verify(storage, never()).abort(anyString(), anyString());
    }

    @Test
    void versionedCancellationOnlyAbortsItsStoredUploadAndKeepsQuotaWhileAnotherUploadRemains() {
        processor = configuredProcessor(true, true, true, 3, 20 * 1024 * MIB, true);
        UUID id = create(1, "image/png", 12).sessionId();
        String objectKey = sessions.values.get(id).objectKey();
        when(storage.findUploads(objectKey)).thenReturn(List.of("upload-id", "other-id"), List.of("other-id"));

        expect(STORAGE, () -> processor.cancel(1, id));

        assertThat(sessions.values.get(id).getStatus()).isEqualTo(CANCELING);
        assertThat(sessions.ownerActiveBytes(1)).isEqualTo(12);
        verify(storage).abort(objectKey, "upload-id");
        verify(storage, never()).abort(objectKey, "other-id");

        now = sessions.values.get(id).getLeaseUntil().plusSeconds(1);
        when(storage.findUploads(objectKey)).thenReturn(List.of());

        assertThat(processor.cancel(1, id).status()).isEqualTo(CANCELED);
        assertThat(processor.cancel(1, id).status()).isEqualTo(CANCELED);
        assertThat(sessions.ownerActiveBytes(1)).isZero();
        verify(storage, times(1)).abort(anyString(), anyString());
    }

    @Test
    void partLengthDigestAndRefreshRemainBoundToReservedSession() {
        var session = create(1, "video/mp4", PART_SIZE + 2);
        now = session.expiresAt().minusSeconds(40);
        var ticket = processor.issuePart(1, session.sessionId(), 2, CHECKSUM);
        assertThat(ticket.contentLength()).isEqualTo(2);
        assertThat(ticket.expiresAt()).isBefore(session.expiresAt());
        assertThat(ticket.headers()).containsEntry("x-amz-checksum-sha256", CHECKSUM);
        expect(CHECKSUM_CHANGED, () -> processor.issuePart(1, session.sessionId(), 2, OTHER_CHECKSUM));
        processor.issuePart(1, session.sessionId(), 2, CHECKSUM);
        expect(PART_ISSUE_LIMIT, () -> processor.issuePart(1, session.sessionId(), 2, CHECKSUM));
        verify(storage, times(2)).presignPart(anyString(), eq("upload-id"), eq(2), eq(2L), eq(CHECKSUM), any());
    }

    @Test
    void completionUsesStoredPartFieldsAndKeepsCompletedBytesReserved() {
        processor = configuredProcessor(true, true, true, 3, 3 * 1024 * MIB);
        var session = create(1, "video/mp4", PART_SIZE + 50);
        UUID id = session.sessionId();
        processor.issuePart(1, id, 1, CHECKSUM);
        processor.issuePart(1, id, 2, OTHER_CHECKSUM);
        var key = sessions.values.get(id).objectKey();
        var requested = List.of(new MultipartUploadPartCommand(2, "second"), new MultipartUploadPartCommand(1, "\"first\""));
        var stored = List.of(new Part(1, PART_SIZE, "first", CHECKSUM), new Part(2, 50, "second", OTHER_CHECKSUM));

        when(storage.listParts(key, "upload-id")).thenReturn(List.of(stored.getFirst(), new Part(2, 50, "second", CHECKSUM)));
        expect(PARTS_MISMATCH, () -> processor.complete(1, id, requested));
        verify(storage, never()).complete(anyString(), anyString(), any());
        verifyNoInteractions(scanEvents);
        assertThat(processor.get(1, id).status()).isEqualTo(UPLOADING);

        when(storage.listParts(key, "upload-id")).thenReturn(stored);
        when(storage.head(key)).thenReturn(Optional.of(new Head(PART_SIZE + 50, "video/mp4")));
        assertThat(processor.complete(1, id, requested).status()).isEqualTo(UPLOADED);
        assertThat(processor.complete(1, id, requested).status()).isEqualTo(UPLOADED);
        expect(STATE, () -> processor.cancel(1, id));
        verify(storage, times(1)).complete(key, "upload-id", stored);
        verify(scanEvents, times(1)).requestScan(id, key, "video/mp4", PART_SIZE + 50);
        assertThat(sessions.environmentReservedBytes()).isEqualTo(PART_SIZE + 50);
    }

    @Test
    void expiredCompletionRecoversObjectFromHeadBeforeConsideringAbort() {
        processor = configuredProcessor(true, true, true, 3, 20 * 1024 * MIB);
        var session = create(1, "image/png", 20);
        UUID id = session.sessionId();
        processor.issuePart(1, id, 1, CHECKSUM);
        var key = sessions.values.get(id).objectKey();
        var stored = List.of(new Part(1, 20, "first", CHECKSUM));
        when(storage.listParts(key, "upload-id")).thenReturn(stored);
        when(storage.head(key)).thenReturn(Optional.empty());
        expect(STORAGE, () -> processor.complete(1, id, List.of(new MultipartUploadPartCommand(1, "first"))));
        verifyNoInteractions(scanEvents);

        now = session.expiresAt().plusSeconds(1);
        when(storage.head(key)).thenReturn(Optional.of(new Head(20, "image/png")));
        processor.cleanupExpired();
        assertThat(processor.get(1, id).status()).isEqualTo(UPLOADED);
        processor.cleanupExpired();
        verify(scanEvents, times(1)).requestScan(id, key, "image/png", 20);
        assertThat(sessions.environmentReservedBytes()).isEqualTo(20);
        verify(storage, never()).abort(anyString(), anyString());
    }

    @Test
    void completionDoesNotRequestScanWhenFlagIsOff() {
        var session = create(1, "image/png", 20);
        UUID id = session.sessionId();
        processor.issuePart(1, id, 1, CHECKSUM);
        String key = sessions.values.get(id).objectKey();
        when(storage.listParts(key, "upload-id")).thenReturn(List.of(new Part(1, 20, "first", CHECKSUM)));
        when(storage.head(key)).thenReturn(Optional.of(new Head(20, "image/png")));

        assertThat(processor.complete(1, id, List.of(new MultipartUploadPartCommand(1, "first"))).status()).isEqualTo(UPLOADED);
        verifyNoInteractions(scanEvents);
    }

    @Test
    void versionedCompletionKeepsStoredIdentityAcrossFlagChangesAndRetriesOnlyTheExactHead() {
        processor = configuredProcessor(true, true, true, 3, 20 * 1024 * MIB, true);
        var upload = create(1, "image/png", 20);
        UUID id = upload.sessionId();
        UUID version = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        processor.issuePart(1, id, 1, CHECKSUM);
        String key = sessions.values.get(id).objectKey();
        var stored = List.of(new Part(1, 20, "first", CHECKSUM));
        var submitted = List.of(new MultipartUploadPartCommand(1, "first"));
        when(storage.listParts(key, "upload-id")).thenReturn(stored);
        when(storage.complete(key, "upload-id", stored)).thenReturn(new Completion(version.toString(), "source-etag"));
        var pinned = Optional.of(new Head(20, "image/png", version.toString(), "source-etag"));
        when(storage.head(key, version.toString())).thenReturn(pinned, Optional.empty(), pinned);
        when(scanEvents.requestVersionedScan(id, key, "image/png", 20, version)).thenReturn(event);

        processor = configuredProcessor(true, true, false, 3, 20 * 1024 * MIB);
        expect(STORAGE, () -> processor.complete(1, id, submitted));
        assertThat(sessions.values.get(id).getSourceVersionId()).isEqualTo(version);
        assertThat(sessions.values.get(id).getScanRequestEventId()).isNull();
        verifyNoInteractions(scanEvents);

        now = now.plus(MultipartUploadProperties.OPERATION_LEASE).plusSeconds(1);
        processor = configuredProcessor(true, true, true, 3, 20 * 1024 * MIB);
        expect(STORAGE, () -> processor.complete(1, id, submitted));
        assertThat(sessions.values.get(id).getStatus()).isEqualTo(COMPLETING);

        now = now.plus(MultipartUploadProperties.OPERATION_LEASE).plusSeconds(1);
        assertThat(processor.complete(1, id, submitted).status()).isEqualTo(UPLOADED);
        assertThat(sessions.values.get(id).getScanRequestEventId()).isEqualTo(event);
        assertThat(sessions.ownerActiveBytes(1)).isZero();
        assertThat(sessions.environmentReservedBytes()).isEqualTo(20);
        verify(storage).complete(key, "upload-id", stored);
        verify(storage, never()).head(key);
        verify(scanEvents).requestVersionedScan(id, key, "image/png", 20, version);
    }

    @Test
    void unprovenVersionedCompletionNeverInfersFromLatestOrReleasesReservedBytes() {
        processor = configuredProcessor(true, true, true, 3, 20 * 1024 * MIB, true);
        var upload = create(1, "image/png", 20);
        UUID id = upload.sessionId();
        processor.issuePart(1, id, 1, CHECKSUM);
        String key = sessions.values.get(id).objectKey();
        var stored = List.of(new Part(1, 20, "first", CHECKSUM));
        when(storage.listParts(key, "upload-id")).thenReturn(stored);
        when(storage.complete(key, "upload-id", stored)).thenReturn(new Completion("null", "source-etag"));

        expect(STORAGE, () -> processor.complete(1, id, List.of(new MultipartUploadPartCommand(1, "first"))));
        now = upload.expiresAt().plusSeconds(1);
        expect(STORAGE, () -> processor.cancel(1, id));
        processor.cleanupExpired();
        assertThat(sessions.values.get(id).getStatus()).isEqualTo(COMPLETING);
        assertThat(sessions.values.get(id).getSourceVersionId()).isNull();
        assertThat(sessions.environmentReservedBytes()).isEqualTo(20);
        verify(storage, never()).head(key);
        verify(storage, never()).abort(anyString(), anyString());
        verifyNoInteractions(scanEvents);
    }

    @Test
    void issuingOffAllowsCleanupAndQuotaReleaseOnlyAfterStorageIsClear() {
        var session = create(1, "image/png", 50);
        UUID id = session.sessionId();
        var key = sessions.values.get(id).objectKey();
        processor = configuredProcessor(true, false, 3, 20 * 1024 * MIB);
        expect(DISABLED, () -> create(1, "image/png", 50));
        expect(DISABLED, () -> processor.issuePart(1, id, 1, CHECKSUM));

        now = session.expiresAt().plusSeconds(1);
        when(storage.findUploads(key)).thenReturn(List.of("upload-id"), List.of("upload-id"), List.of("upload-id"), List.of());
        processor.cleanupExpired();
        assertThat(sessions.environmentReservedBytes()).isEqualTo(50);
        now = now.plusSeconds(91);
        processor.cleanupExpired();
        assertThat(processor.get(1, id).status()).isEqualTo(EXPIRED);
        assertThat(sessions.environmentReservedBytes()).isZero();
        verify(storage, times(2)).abort(key, "upload-id");
    }

    @Test
    void quotaRejectsAdditionalOwnersBeforeStorageCreationWhenEnvironmentLimitIsReserved() {
        processor = configuredProcessor(true, true, 3, 3 * 1024 * MIB);
        create(1, "video/mp4", 1024 * MIB);
        create(2, "video/mp4", 1024 * MIB);
        create(3, "video/mp4", 1024 * MIB);
        expect(QUOTA, () -> create(4, "image/jpeg", 1));
        verify(storage, times(3)).create(anyString(), anyString());
    }

    @Test
    void uploadedPartsListsOnlyReusablePartsInNumberOrderEvenWhenIssuanceIsOff() {
        var session = create(1, "video/mp4", 5 * PART_SIZE + 50);
        UUID id = session.sessionId();
        var key = sessions.values.get(id).objectKey();
        for (int number : List.of(1, 2, 3, 4, 6)) {
            processor.issuePart(1, id, number, CHECKSUM);
        }
        processor = configuredProcessor(true, false, 3, 20 * 1024 * MIB);
        when(storage.listParts(key, "upload-id")).thenReturn(List.of(
            new Part(6, 50, "last", CHECKSUM),
            new Part(3, PART_SIZE, "wrong-checksum", OTHER_CHECKSUM),
            new Part(1, PART_SIZE, "\"first\"", CHECKSUM),
            new Part(2, PART_SIZE - 1, "wrong-size", CHECKSUM),
            new Part(4, PART_SIZE, "\"\"", CHECKSUM),
            new Part(5, PART_SIZE, "never-issued", CHECKSUM),
            new Part(7, 50, "out-of-range", CHECKSUM)));

        assertThat(processor.uploadedParts(1, id)).containsExactly(
            new MultipartUploadInfo.UploadedPart(1, PART_SIZE, "\"first\"", CHECKSUM),
            new MultipartUploadInfo.UploadedPart(6, 50, "last", CHECKSUM));
    }

    @Test
    void uploadedPartsRejectsDisabledForeignMissingAndExpiredSessionsBeforeStorageLookup() {
        var session = create(1, "image/png", 50);
        UUID id = session.sessionId();
        expect(NOT_FOUND, () -> processor.uploadedParts(2, id));
        expect(NOT_FOUND, () -> processor.uploadedParts(1, UUID.randomUUID()));
        now = session.expiresAt();
        expect(STATE, () -> processor.uploadedParts(1, id));
        processor = configuredProcessor(false, false, 3, 20 * 1024 * MIB);
        expect(DISABLED, () -> processor.uploadedParts(1, id));
        verify(storage, never()).listParts(anyString(), anyString());
    }

    @Test
    void uploadedPartsReportsStorageFailureWhileSessionIsStillActive() {
        var session = create(1, "image/png", 50);
        var key = sessions.values.get(session.sessionId()).objectKey();
        when(storage.listParts(key, "upload-id")).thenThrow(new MultipartUploadException(STORAGE));

        expect(STORAGE, () -> processor.uploadedParts(1, session.sessionId()));
    }

    @Test
    void uploadedPartsRechecksExpiryAfterStorageLookup() {
        var session = create(1, "image/png", 50);
        var key = sessions.values.get(session.sessionId()).objectKey();
        when(storage.listParts(key, "upload-id")).thenAnswer(invocation -> {
            now = session.expiresAt();
            return List.of();
        });

        expect(STATE, () -> processor.uploadedParts(1, session.sessionId()));
    }

    private MultipartUploadProcessor configuredProcessor(boolean enabled, boolean issueEnabled, int ownerSessions, long environmentMax) {
        return configuredProcessor(enabled, issueEnabled, false, ownerSessions, environmentMax);
    }

    private MultipartUploadProcessor configuredProcessor(boolean enabled, boolean issueEnabled, boolean scanRequestEnabled,
        int ownerSessions, long environmentMax) {
        return configuredProcessor(enabled, issueEnabled, scanRequestEnabled, ownerSessions, environmentMax, false);
    }

    private MultipartUploadProcessor configuredProcessor(boolean enabled, boolean issueEnabled, boolean scanRequestEnabled,
        int ownerSessions, long environmentMax, boolean versionedSourceEnabled) {
        var properties = new MultipartUploadProperties(enabled, issueEnabled, scanRequestEnabled, Duration.ofSeconds(120), null, null, null, null, null, null,
            800 * MIB, 1024 * MIB, PART_SIZE, Duration.ofMinutes(10), Duration.ofHours(24), ownerSessions, 3 * 1024 * MIB, environmentMax, 2,
            versionedSourceEnabled);
        return new MultipartUploadProcessor(new MultipartUploadSessionProcessor(sessions, properties, clock, scanEvents), storage, properties, clock);
    }

    private MultipartUploadInfo create(long owner, String type, long bytes) {
        return processor.create(owner, UUID.randomUUID().toString(), type, bytes).info();
    }

    private static void expect(MultipartUploadErrorCode code, Executable action) {
        assertThatThrownBy(action::execute).isInstanceOfSatisfying(MultipartUploadException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    private static final class MemorySessions implements MultipartUploadSessionPort {
        private final Map<UUID, MultipartUploadSession> values = new HashMap<>();

        @Override
        public boolean lockQuota() {
            return true;
        }

        @Override
        public long environmentReservedBytes() {
            return values.values().stream().filter(session -> !MultipartUploadStatus.RELEASED.contains(session.getStatus()))
                .mapToLong(MultipartUploadSession::getContentLength).sum();
        }

        @Override
        public long ownerActiveBytes(long ownerId) {
            return values.values().stream().filter(session -> session.getOwnerId() == ownerId
                && MultipartUploadStatus.OPEN.contains(session.getStatus())).mapToLong(MultipartUploadSession::getContentLength).sum();
        }

        @Override
        public long ownerActiveSessions(long ownerId) {
            return values.values().stream().filter(session -> session.getOwnerId() == ownerId
                && MultipartUploadStatus.OPEN.contains(session.getStatus())).count();
        }

        @Override
        public Optional<MultipartUploadSession> find(UUID id, long ownerId) {
            return lock(id).filter(session -> session.getOwnerId() == ownerId);
        }

        @Override
        public Optional<MultipartUploadSession> lockByIdempotency(long ownerId, UUID key) {
            return values.values().stream().filter(session -> session.getOwnerId() == ownerId && session.getIdempotencyKey().equals(key))
                .map(MemorySessions::copy).findFirst();
        }

        @Override
        public Optional<MultipartUploadSession> lock(UUID id) {
            return Optional.ofNullable(values.get(id)).map(MemorySessions::copy);
        }

        @Override
        public void save(MultipartUploadSession session) {
            values.put(session.getId(), copy(session));
        }

        @Override
        public List<UUID> cleanupCandidates(Instant now, int limit) {
            return values.values().stream().filter(session -> MultipartUploadStatus.OPEN.contains(session.getStatus())
                && (session.expired(now) || session.getStatus() == MultipartUploadStatus.CANCELING) && !session.leaseActive(now))
                .map(MultipartUploadSession::getId).limit(limit).toList();
        }

        @Override
        public List<UUID> quarantineReleaseCandidates(Instant readyCutoff, Instant rejectedCutoff, Instant now, int limit) {
            return values.values().stream().filter(session -> session.quarantineReleaseDue(readyCutoff, rejectedCutoff, now))
                .map(MultipartUploadSession::getId).limit(limit).toList();
        }

        private static MultipartUploadSession copy(MultipartUploadSession session) {
            return new MultipartUploadSessionEntity(session).toDomain();
        }
    }
}
