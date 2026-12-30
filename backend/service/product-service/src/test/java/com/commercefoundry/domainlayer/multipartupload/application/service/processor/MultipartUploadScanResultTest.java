package com.commercefoundry.domainlayer.multipartupload.application.service.processor;

import static com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase.Outcome.APPLIED;
import static com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase.Outcome.CONFLICT;
import static com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase.Outcome.DUPLICATE;
import static com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase.Outcome.UNTRACKED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadScanStatus.READY;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadScanStatus.REJECTED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.UPLOADED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand;
import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand.Decision;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadApprovalPort;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadScanEventPort;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadSessionPort;
import com.commercefoundry.domainlayer.multipartupload.application.service.MultipartUploadScanResultEventFacade;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession.ApprovedObject;
import com.commercefoundry.global.properties.MultipartUploadProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MultipartUploadScanResultTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String MIME = "image/png";
    private static final String SHA256 = "a".repeat(64);
    private static final long BYTES = 123;

    private final MultipartUploadSessionPort store = mock(MultipartUploadSessionPort.class);
    private final MultipartUploadScanEventPort events = mock(MultipartUploadScanEventPort.class);
    private final MultipartUploadApprovalPort approvals = mock(MultipartUploadApprovalPort.class);
    private final MultipartUploadSessionProcessor sessions =
        new MultipartUploadSessionProcessor(store, mock(MultipartUploadProperties.class), Clock.fixed(NOW, ZoneOffset.UTC), events);
    private final MultipartUploadScanResultEventFacade results = new MultipartUploadScanResultEventFacade(sessions, new MultipartUploadApprovalProcessor(approvals));

    @Test
    void passPromotesOnlyAfterVerificationAndTheSameResultIsIdempotent() {
        var request = UUID.randomUUID();
        var session = completed(request);
        var pass = pass(session, request, BYTES);
        when(approvals.approve(session.objectKey(), session.approvedObjectKey(), BYTES, MIME, SHA256))
            .thenReturn(Optional.of(new ApprovedObject("approval-etag", "approval-version")));

        assertThat(results.accept(pass)).isEqualTo(APPLIED);
        assertThat(results.accept(pass)).isEqualTo(DUPLICATE);
        assertThat(results.accept(reject(session, request))).isEqualTo(CONFLICT);
        assertThat(session.getStatus()).isEqualTo(UPLOADED);
        assertThat(session.getScanStatus()).isEqualTo(READY);
        assertThat(session.getApprovedSha256()).isEqualTo(SHA256);
        assertThat(session.getApprovedEtag()).isEqualTo("approval-etag");
        assertThat(session.getApprovedVersionId()).isEqualTo("approval-version");
        assertThat(session.getScanFinalizedAt()).isEqualTo(NOW);
        assertThat(session.getQuarantineReleasedAt()).isNull();
        verify(events).recordResult(request, NOW);
        verify(approvals).approve(session.objectKey(), session.approvedObjectKey(), BYTES, MIME, SHA256);
    }

    @Test
    void untrackedAndUnexpectedRequestsNeverReadOrCopyObjects() {
        var request = UUID.randomUUID();
        var legacy = completed(null);
        var tracked = completed(request);

        assertThat(results.accept(pass(legacy, request, BYTES))).isEqualTo(UNTRACKED);
        assertThat(results.accept(pass(tracked, UUID.randomUUID(), BYTES))).isEqualTo(CONFLICT);
        assertThat(legacy.getScanStatus()).isNull();
        assertThat(tracked.getScanStatus()).isNull();
        verifyNoInteractions(approvals, events);
    }

    @Test
    void versionedResultsMustMatchTheBoundVersionBeforeAResultCanBeAppliedOrDeduplicated() {
        UUID request = UUID.randomUUID();
        UUID source = UUID.randomUUID();
        var session = completed(request, source);
        var pass = new MultipartUploadScanResultCommand(session.getId(), request, Decision.PASS, "clean", SHA256, BYTES, MIME, source);
        var wrongVersion = new MultipartUploadScanResultCommand(session.getId(), request, Decision.REJECT, "detection", null, 0, null, UUID.randomUUID());
        when(approvals.approveVersioned(session, SHA256)).thenReturn(Optional.of(new ApprovedObject("approved-etag", "approved-version")));

        assertThat(results.accept(pass(session, request, BYTES))).isEqualTo(CONFLICT);
        assertThat(results.accept(wrongVersion)).isEqualTo(CONFLICT);
        verifyNoInteractions(approvals, events);
        assertThat(results.accept(pass)).isEqualTo(APPLIED);
        assertThat(results.accept(pass)).isEqualTo(DUPLICATE);
        assertThat(results.accept(wrongVersion)).isEqualTo(CONFLICT);
        assertThat(session.getScanStatus()).isEqualTo(READY);
        verify(approvals).approveVersioned(session, SHA256);
    }

    @Test
    void workerRejectAndSessionMetadataMismatchRetainTheQuarantine() {
        var request = UUID.randomUUID();
        var denied = completed(request);
        var unexpected = completed(UUID.randomUUID());

        assertThat(results.accept(reject(denied, request))).isEqualTo(APPLIED);
        assertThat(results.accept(pass(unexpected, unexpected.getScanRequestEventId(), BYTES + 1))).isEqualTo(APPLIED);
        assertThat(denied.getScanStatus()).isEqualTo(REJECTED);
        assertThat(unexpected.getScanStatus()).isEqualTo(REJECTED);
        assertThat(denied.getApprovedSha256()).isNull();
        assertThat(unexpected.getApprovedSha256()).isNull();
        assertThat(denied.getScanFinalizedAt()).isEqualTo(NOW);
        verifyNoInteractions(approvals);
    }

    @Test
    void anIoFailureLeavesTheSameResultRetryableAndAnIntegrityMismatchStaysRejected() {
        var request = UUID.randomUUID();
        var session = completed(request);
        var pass = pass(session, request, BYTES);
        when(approvals.approve(session.objectKey(), session.approvedObjectKey(), BYTES, MIME, SHA256))
            .thenThrow(new IllegalStateException("temporary")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> results.accept(pass)).hasMessage("temporary");
        assertThat(session.getScanStatus()).isNull();
        assertThat(session.getScanFinalizedAt()).isNull();
        assertThat(session.getLeaseToken()).isNull();
        verifyNoInteractions(events);
        assertThat(results.accept(reject(session, request))).isEqualTo(CONFLICT);
        assertThat(results.accept(pass)).isEqualTo(APPLIED);
        assertThat(results.accept(pass)).isEqualTo(DUPLICATE);
        assertThat(session.getScanStatus()).isEqualTo(REJECTED);
        assertThat(session.getApprovedSha256()).isNull();
        verify(approvals, times(2)).approve(session.objectKey(), session.approvedObjectKey(), BYTES, MIME, SHA256);
        verify(events).recordResult(request, NOW);
    }

    private MultipartUploadSession completed(UUID request) {
        return completed(request, null);
    }

    private MultipartUploadSession completed(UUID request, UUID sourceVersion) {
        var session = MultipartUploadSession.create(1, UUID.randomUUID(), MIME, BYTES, BYTES, NOW.plusSeconds(900), sourceVersion != null);
        session.created("upload-id");
        session.claimCompletion(UUID.randomUUID(), NOW.plusSeconds(5));
        session.recordCompletionAttempt();
        if (sourceVersion != null) {
            session.bindSourceVersion(sourceVersion, "source-etag");
        }
        session.uploaded(request);
        when(store.lock(session.getId())).thenReturn(Optional.of(session));
        return session;
    }

    private static MultipartUploadScanResultCommand pass(MultipartUploadSession session, UUID request, long bytes) {
        return new MultipartUploadScanResultCommand(session.getId(), request, Decision.PASS, "clean", SHA256, bytes, MIME);
    }

    private static MultipartUploadScanResultCommand reject(MultipartUploadSession session, UUID request) {
        return new MultipartUploadScanResultCommand(session.getId(), request, Decision.REJECT, "detection", null, 0, null);
    }
}
