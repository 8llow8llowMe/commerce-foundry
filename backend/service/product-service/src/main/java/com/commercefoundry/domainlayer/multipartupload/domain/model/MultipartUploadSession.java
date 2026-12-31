package com.commercefoundry.domainlayer.multipartupload.domain.model;

import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.CANCELED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.CANCELING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.COMPLETING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.CREATING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.EXPIRED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.UPLOADED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.UPLOADING;

import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class MultipartUploadSession {

    private final UUID id;
    private final long ownerId;
    private final UUID idempotencyKey;
    private final String contentType;
    private final long contentLength;
    private final long partSize;
    private final Instant expiresAt;
    private MultipartUploadStatus status;
    private String uploadId;
    private String pinnedParts;
    private UUID leaseToken;
    private Instant leaseUntil;
    private MultipartUploadStatus cleanupTarget;
    private boolean completionAttempted;
    private UUID scanRequestEventId;
    private MultipartUploadScanStatus scanStatus;
    private String scanResultFingerprint;
    private String approvedSha256;
    private String approvedEtag;
    private String approvedVersionId;
    private Instant scanFinalizedAt;
    private Instant quarantineReleasedAt;
    private final boolean versionedSourceRequired;
    private UUID sourceVersionId;
    private String sourceEtag;

    public static MultipartUploadSession create(long ownerId, UUID idempotencyKey, String contentType, long contentLength,
                                                long partSize, Instant expiresAt) {
        return create(ownerId, idempotencyKey, contentType, contentLength, partSize, expiresAt, false);
    }

    public static MultipartUploadSession create(long ownerId, UUID idempotencyKey, String contentType, long contentLength,
                                                long partSize, Instant expiresAt, boolean versionedSourceRequired) {
        return new MultipartUploadSession(UUID.randomUUID(), ownerId, idempotencyKey, contentType, contentLength, partSize, expiresAt,
            CREATING, null, "", null, null, null, false, null, null, null, null, null, null, null, null, versionedSourceRequired, null, null);
    }

    public String objectKey() {
        return "quarantine/" + id;
    }

    public String approvedObjectKey() {
        return "approved/v1/" + id;
    }

    public int partCount() {
        return Math.toIntExact((contentLength - 1) / partSize + 1);
    }

    public long partLength(int partNumber) {
        return partNumber == partCount() ? contentLength - partSize * (partNumber - 1) : partSize;
    }

    public boolean leaseActive(Instant now) {
        return leaseUntil != null && leaseUntil.isAfter(now);
    }

    public boolean expired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    public boolean ownsLease(UUID token, Instant now) {
        return token.equals(leaseToken) && leaseActive(now);
    }

    public void claimCreate(UUID token, Instant until) {
        requireStatus(CREATING);
        lease(token, until);
    }

    public void created(String createdUploadId) {
        requireStatus(CREATING);
        uploadId = createdUploadId;
        status = UPLOADING;
        releaseLease();
    }

    public void claimCompletion(UUID token, Instant until) {
        if (status != UPLOADING && status != COMPLETING) {
            throw new IllegalStateException("업로드를 완료할 수 없는 상태입니다.");
        }
        status = COMPLETING;
        lease(token, until);
    }

    public void renewLease(UUID token, Instant until) {
        if (!token.equals(leaseToken)) {
            throw new IllegalStateException("다른 작업의 lease는 갱신할 수 없습니다.");
        }
        leaseUntil = until;
    }

    public void recordCompletionAttempt() {
        requireStatus(COMPLETING);
        completionAttempted = true;
    }

    public boolean hasUnconfirmedVersionedCreation() {
        return versionedSourceRequired && !completionAttempted && MultipartUploadStatus.OPEN.contains(status)
            && (uploadId == null || uploadId.isBlank());
    }

    public boolean hasUnconfirmedVersionedCompletion() {
        return versionedSourceRequired && completionAttempted && (sourceVersionId == null || sourceEtag == null);
    }

    public void bindSourceVersion(UUID versionId, String etag) {
        requireStatus(COMPLETING);
        if (!versionedSourceRequired || !completionAttempted || sourceVersionId != null
            || versionId == null || etag == null || etag.isBlank() || etag.length() > 1024) {
            throw new IllegalStateException("업로드 완료 버전을 기록할 수 없는 상태입니다.");
        }
        sourceVersionId = versionId;
        sourceEtag = etag;
    }

    public void rejectedParts() {
        requireStatus(COMPLETING);
        if (!completionAttempted) {
            status = UPLOADING;
        }
        releaseLease();
    }

    public void claimCleanup(boolean expired, UUID token, Instant until) {
        if (!MultipartUploadStatus.OPEN.contains(status)) {
            throw new IllegalStateException("업로드를 정리할 수 없는 상태입니다.");
        }
        if (status != CANCELING) {
            cleanupTarget = expired ? EXPIRED : CANCELED;
            status = CANCELING;
        }
        lease(token, until);
    }

    public void uploaded(UUID requestEventId) {
        if (!completionAttempted || (status != COMPLETING && status != CANCELING)) {
            throw new IllegalStateException("조립을 확인할 수 없는 상태입니다.");
        }
        if (versionedSourceRequired && (sourceVersionId == null || sourceEtag == null || requestEventId == null)) {
            throw new IllegalStateException("검사 요청과 원본 버전이 확인되지 않은 상태입니다.");
        }
        status = UPLOADED;
        scanRequestEventId = requestEventId;
        uploadId = null;
        releaseLease();
    }

    public void claimScan(UUID token, Instant until, String fingerprint) {
        requirePendingScan();
        scanResultFingerprint = fingerprint;
        lease(token, until);
    }

    public void finishScan(String sha256, String etag, String versionId, Instant now) {
        requirePendingScan();
        scanStatus = sha256 == null ? MultipartUploadScanStatus.REJECTED : MultipartUploadScanStatus.READY;
        approvedSha256 = sha256;
        approvedEtag = etag;
        approvedVersionId = versionId;
        scanFinalizedAt = now;
        releaseLease();
    }

    public boolean quarantineReleaseDue(Instant readyCutoff, Instant rejectedCutoff, Instant now) {
        if (versionedSourceRequired || status != UPLOADED || scanStatus == null || scanFinalizedAt == null
            || quarantineReleasedAt != null || leaseActive(now)) {
            return false;
        }
        Instant cutoff = switch (scanStatus) {
            case READY -> readyCutoff;
            case REJECTED -> rejectedCutoff;
        };
        return !scanFinalizedAt.isAfter(cutoff);
    }

    public void claimQuarantineRelease(UUID token, Instant until) {
        requireUnreleasedFinalizedQuarantine();
        lease(token, until);
    }

    public void quarantineReleased(Instant now) {
        requireUnreleasedFinalizedQuarantine();
        quarantineReleasedAt = now;
        releaseLease();
    }

    private void requireUnreleasedFinalizedQuarantine() {
        requireStatus(UPLOADED);
        if (versionedSourceRequired || scanStatus == null || scanFinalizedAt == null || quarantineReleasedAt != null) {
            throw new IllegalStateException("격리 원본을 회수할 수 없는 세션입니다.");
        }
    }

    public void releaseScan() {
        requirePendingScan();
        releaseLease();
    }

    private void requirePendingScan() {
        requireStatus(UPLOADED);
        if (scanRequestEventId == null || scanStatus != null) {
            throw new IllegalStateException("검사 결과를 기록할 수 없는 세션입니다.");
        }
    }

    public void cleaned() {
        requireStatus(CANCELING);
        if (versionedSourceRequired && completionAttempted) {
            throw new IllegalStateException("조립을 시도한 버전 업로드의 정리를 확인할 수 없습니다.");
        }
        if (hasUnconfirmedVersionedCreation()) {
            throw new IllegalStateException("생성이 확인되지 않은 버전 업로드의 정리를 확인할 수 없습니다.");
        }
        status = cleanupTarget;
        uploadId = null;
        releaseLease();
    }

    public PinnedPart pinnedPart(int number) {
        String[] slots = pinnedParts.split(",", -1);
        if (number > slots.length || slots[number - 1].isEmpty()) {
            return new PinnedPart(null, 0);
        }
        String[] part = slots[number - 1].split("\\.");
        return new PinnedPart(part[0], Integer.parseInt(part[1]));
    }

    public void pinChecksum(int number, String sha256) {
        requireStatus(UPLOADING);
        PinnedPart existing = pinnedPart(number);
        String[] parts = Arrays.copyOf(pinnedParts.split(",", -1), partCount());
        Arrays.setAll(parts, index -> parts[index] == null ? "" : parts[index]);
        parts[number - 1] = sha256 + "." + (existing.issueCount() + 1);
        pinnedParts = String.join(",", parts);
    }

    private void lease(UUID token, Instant until) {
        leaseToken = token;
        leaseUntil = until;
    }

    private void releaseLease() {
        leaseToken = null;
        leaseUntil = null;
    }

    private void requireStatus(MultipartUploadStatus expected) {
        if (status != expected) {
            throw new IllegalStateException("업로드의 상태 전이가 허용되지 않습니다.");
        }
    }

    public record PinnedPart(String checksum, int issueCount) {
    }

    public record ApprovedObject(String etag, String versionId) {
    }
}
