package com.commercefoundry.domainlayer.multipartupload.application.service.processor;

import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.CHECKSUM_CHANGED;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.IDEMPOTENCY;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.NOT_FOUND;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.PART_ISSUE_LIMIT;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.PART_NUMBER;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.PROCESSING;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.QUOTA;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.SIZE;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.STATE;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.STORAGE;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.CANCELING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.COMPLETING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.CREATING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.UPLOADED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.UPLOADING;

import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand;
import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadException;
import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase.Outcome;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadScanEventPort;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadSessionPort;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession.ApprovedObject;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus;
import com.commercefoundry.global.properties.MultipartUploadProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** DB 행 잠금은 상태 전이와 quota 확인에만 사용한다. 외부 호출은 lease를 확보한 다음 트랜잭션 밖에서 수행한다. */
@Component
@RequiredArgsConstructor
public class MultipartUploadSessionProcessor {
    // 승인 저장소의 호출·본문 읽기 한도(각각 최대 120초)보다 길게 잡는다.
    private static final Duration SCAN_APPROVAL_LEASE = Duration.ofMinutes(5);

    private final MultipartUploadSessionPort sessions;
    private final MultipartUploadProperties properties;
    private final Clock clock;
    private final MultipartUploadScanEventPort scanEvents;

    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 5)
    public Optional<Operation> tryReserve(
        long owner, UUID idempotencyKey, String contentType, long contentLength, long maximumBytes, boolean versioningVerified
    ) {
        // 새 예약끼리 단일 행을 기준으로 직렬화한다. 해제와 겹칠 때에는 이미 해제된 예약만 빠질 수 있다.
        if (!sessions.lockQuota()) {
            throw new MultipartUploadException(STORAGE);
        }

        var existing = sessions.lockByIdempotency(owner, idempotencyKey);
        Instant now = clock.instant();
        if (existing.isPresent()) {
            var session = existing.get();
            if (!session.getContentType().equals(contentType) || session.getContentLength() != contentLength) {
                throw new MultipartUploadException(IDEMPOTENCY);
            }
            if (session.getStatus() != CREATING) {
                return Optional.of(new Operation(session, false));
            }
            requireUnexpired(session, now);
            requireAvailableLease(session, now);
            session.claimCreate(UUID.randomUUID(), now.plus(MultipartUploadProperties.OPERATION_LEASE));
            sessions.save(session);
            return Optional.of(new Operation(session, false));
        }

        if (contentLength > maximumBytes) {
            throw new MultipartUploadException(SIZE);
        }
        if (sessions.ownerActiveSessions(owner) >= properties.ownerMaxActiveSessions()
            || sessions.ownerReservedBytes(owner) > properties.ownerMaxBytes() - contentLength
            || sessions.environmentReservedBytes() > properties.environmentMaxBytes() - contentLength) {
            throw new MultipartUploadException(QUOTA);
        }
        if (properties.versionedSourceEnabled() && !versioningVerified) {
            return Optional.empty();
        }
        var session = MultipartUploadSession.create(owner, idempotencyKey, contentType, contentLength, properties.partSize(),
            now.plus(properties.sessionTtl()), properties.versionedSourceEnabled());
        session.claimCreate(UUID.randomUUID(), now.plus(MultipartUploadProperties.OPERATION_LEASE));
        sessions.save(session);
        return Optional.of(new Operation(session, true));
    }

    @Transactional(readOnly = true)
    public MultipartUploadSession find(long owner, UUID id) {
        return sessions.find(id, owner).orElseThrow(() -> new MultipartUploadException(NOT_FOUND));
    }

    @Transactional(timeout = 5)
    public MultipartUploadSession issuePart(long owner, UUID id, int number, String checksum) {
        var session = owned(id, owner);
        if (session.getStatus() != UPLOADING) {
            throw new MultipartUploadException(STATE);
        }
        requireUnexpired(session, clock.instant());
        if (number < 1 || number > session.partCount()) {
            throw new MultipartUploadException(PART_NUMBER);
        }
        var pinned = session.pinnedPart(number);
        if (pinned.checksum() != null && !pinned.checksum().equals(checksum)) {
            throw new MultipartUploadException(CHECKSUM_CHANGED);
        }
        if (pinned.issueCount() >= properties.partIssueLimit()) {
            throw new MultipartUploadException(PART_ISSUE_LIMIT);
        }
        session.pinChecksum(number, checksum);
        sessions.save(session);
        return session;
    }

    @Transactional(timeout = 5)
    public MultipartUploadSession claimCompletion(long owner, UUID id) {
        var session = owned(id, owner);
        if (session.getStatus() == UPLOADED) {
            return session;
        }
        Instant now = clock.instant();
        requireUnexpired(session, now);
        if (session.getStatus() != UPLOADING && session.getStatus() != COMPLETING) {
            throw new MultipartUploadException(STATE);
        }
        requireAvailableLease(session, now);
        session.claimCompletion(UUID.randomUUID(), now.plus(MultipartUploadProperties.OPERATION_LEASE));
        sessions.save(session);
        return session;
    }

    @Transactional(timeout = 5)
    public MultipartUploadSession cancel(long owner, UUID id) {
        var session = owned(id, owner);
        if (session.getStatus() == UPLOADED) {
            throw new MultipartUploadException(STATE);
        }
        if (session.hasUnconfirmedVersionedCompletion() || session.hasUnconfirmedVersionedCreation()) {
            throw new MultipartUploadException(STORAGE);
        }
        return claimCleanup(session, clock.instant());
    }

    @Transactional(timeout = 5)
    public Optional<MultipartUploadSession> claimExpired(UUID id) {
        var session = sessions.lock(id);
        Instant now = clock.instant();
        return session.filter(value -> MultipartUploadStatus.OPEN.contains(value.getStatus())
                && (value.expired(now) || value.getStatus() == CANCELING) && !value.leaseActive(now)
                && !value.hasUnconfirmedVersionedCompletion() && !value.hasUnconfirmedVersionedCreation())
            .map(value -> claimCleanup(value, now));
    }

    @Transactional(readOnly = true)
    public List<UUID> cleanupCandidates(int limit) {
        return sessions.cleanupCandidates(clock.instant(), limit);
    }

    @Transactional(timeout = 5)
    public MultipartUploadSession created(UUID id, UUID token, String uploadId) {
        var session = leased(id, token);
        session.created(uploadId);
        sessions.save(session);
        return session;
    }

    @Transactional(timeout = 5)
    public void beforeCompletion(UUID id, UUID token) {
        var session = leased(id, token);
        session.recordCompletionAttempt();
        renewLease(session, token);
    }

    @Transactional(timeout = 5)
    public MultipartUploadSession bindSourceVersion(UUID id, UUID token, UUID versionId, String etag) {
        var session = leased(id, token);
        session.bindSourceVersion(versionId, etag);
        renewLease(session, token);
        return session;
    }

    @Transactional(timeout = 5)
    public void rejectedParts(UUID id, UUID token) {
        var session = leased(id, token);
        session.rejectedParts();
        sessions.save(session);
    }

    @Transactional(timeout = 5)
    public MultipartUploadSession uploaded(UUID id, UUID token) {
        var session = leased(id, token);
        UUID requestEventId = null;
        if (session.isVersionedSourceRequired()) {
            if (!properties.scanRequestEnabled() || session.getSourceVersionId() == null || session.getSourceEtag() == null) {
                throw new MultipartUploadException(STORAGE);
            }
            requestEventId = scanEvents.requestVersionedScan(id, session.objectKey(), session.getContentType(), session.getContentLength(),
                session.getSourceVersionId());
        } else if (properties.scanRequestEnabled()) {
            requestEventId = scanEvents.requestScan(id, session.objectKey(), session.getContentType(), session.getContentLength());
        }
        session.uploaded(requestEventId);
        sessions.save(session);
        return session;
    }

    @Transactional(timeout = 5)
    public ScanClaim claimScanResult(MultipartUploadScanResultCommand result) {
        var session = sessions.lock(result.sessionId()).orElse(null);
        if (session == null || session.getScanRequestEventId() == null) {
            return new ScanClaim(Outcome.UNTRACKED, null);
        }
        if (session.getStatus() != UPLOADED || !matchesScanRequest(session, result)) {
            return new ScanClaim(Outcome.CONFLICT, null);
        }
        String fingerprint = result.fingerprint();
        if (session.getScanResultFingerprint() != null && !fingerprint.equals(session.getScanResultFingerprint())) {
            return new ScanClaim(Outcome.CONFLICT, null);
        }
        if (session.getScanStatus() != null) {
            return new ScanClaim(Outcome.DUPLICATE, null);
        }
        Instant now = clock.instant();
        requireAvailableLease(session, now);
        session.claimScan(UUID.randomUUID(), now.plus(SCAN_APPROVAL_LEASE), fingerprint);
        sessions.save(session);
        return new ScanClaim(Outcome.APPLIED, session);
    }

    @Transactional(timeout = 5)
    public void finishScanResult(MultipartUploadScanResultCommand result, UUID token, ApprovedObject approval) {
        var session = leased(result.sessionId(), token);
        if (!matchesScanRequest(session, result) || !result.fingerprint().equals(session.getScanResultFingerprint())) {
            throw new MultipartUploadException(PROCESSING);
        }
        Instant now = clock.instant();
        if (approval == null) {
            session.finishScan(null, null, null, now);
        } else {
            session.finishScan(result.sha256(), approval.etag(), approval.versionId(), now);
        }
        sessions.save(session);
        scanEvents.recordResult(result.sourceEventId(), now);
    }

    private static boolean matchesScanRequest(MultipartUploadSession session, MultipartUploadScanResultCommand result) {
        return result.sourceEventId().equals(session.getScanRequestEventId())
            && session.isVersionedSourceRequired() == (result.sourceVersionId() != null)
            && Objects.equals(session.getSourceVersionId(), result.sourceVersionId());
    }

    @Transactional(timeout = 5)
    public void releaseScanResult(UUID id, UUID token) {
        sessions.lock(id).filter(session -> session.getStatus() == UPLOADED && session.getScanStatus() == null
            && token.equals(session.getLeaseToken())).ifPresent(session -> {
                session.releaseScan();
                sessions.save(session);
            });
    }

    @Transactional(timeout = 5)
    public Optional<MultipartUploadSession> claimQuarantineRelease(Duration readyRetention, Duration rejectedRetention) {
        Instant now = clock.instant();
        Instant readyCutoff = now.minus(readyRetention);
        Instant rejectedCutoff = now.minus(rejectedRetention);
        return sessions.quarantineReleaseCandidates(readyCutoff, rejectedCutoff, now, 1).stream().findFirst()
            .flatMap(sessions::lock)
            .filter(session -> session.quarantineReleaseDue(readyCutoff, rejectedCutoff, now))
            .map(session -> {
                // 승인본과 원본의 회수 여부를 확인하는 동안 다른 인스턴스가 같은 세션을 검사하지 않는다.
                session.claimQuarantineRelease(UUID.randomUUID(), now.plus(Duration.ofMinutes(5)));
                sessions.save(session);
                return session;
            });
    }

    @Transactional(timeout = 5)
    public void finishQuarantineRelease(UUID id, UUID token) {
        var session = leased(id, token);
        session.quarantineReleased(clock.instant());
        sessions.save(session);
    }

    @Transactional(timeout = 5)
    public MultipartUploadSession cleaned(UUID id, UUID token) {
        var session = leased(id, token);
        session.cleaned();
        sessions.save(session);
        return session;
    }

    @Transactional(timeout = 5)
    public void renewBeforeMutation(UUID id, UUID token) {
        var session = leased(id, token);
        if (session.getStatus() == CREATING) {
            requireUnexpired(session, clock.instant());
        }
        renewLease(session, token);
    }

    private void renewLease(MultipartUploadSession session, UUID token) {
        session.renewLease(token, clock.instant().plus(MultipartUploadProperties.OPERATION_LEASE));
        sessions.save(session);
    }

    private MultipartUploadSession claimCleanup(MultipartUploadSession session, Instant now) {
        if (!MultipartUploadStatus.OPEN.contains(session.getStatus())) {
            return session;
        }
        requireAvailableLease(session, now);
        session.claimCleanup(session.expired(now), UUID.randomUUID(), now.plus(MultipartUploadProperties.OPERATION_LEASE));
        sessions.save(session);
        return session;
    }

    private MultipartUploadSession owned(UUID id, long owner) {
        return sessions.lock(id).filter(session -> session.getOwnerId() == owner)
            .orElseThrow(() -> new MultipartUploadException(NOT_FOUND));
    }

    private MultipartUploadSession leased(UUID id, UUID token) {
        return sessions.lock(id).filter(session -> session.ownsLease(token, clock.instant()))
            .orElseThrow(() -> new MultipartUploadException(PROCESSING));
    }

    private static void requireUnexpired(MultipartUploadSession session, Instant now) {
        if (session.expired(now)) {
            throw new MultipartUploadException(STATE);
        }
    }

    private static void requireAvailableLease(MultipartUploadSession session, Instant now) {
        if (session.leaseActive(now)) {
            throw new MultipartUploadException(PROCESSING);
        }
    }

    public record ScanClaim(Outcome outcome, MultipartUploadSession session) {
    }

    public record Operation(MultipartUploadSession session, boolean created) {
    }
}
