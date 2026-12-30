package com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadScanStatus;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

@Entity
@Table(name = "multipart_upload_session", indexes = {
    @Index(name = "idx_multipart_upload_session_status_expires_at", columnList = "status, expires_at"),
    @Index(name = "idx_multipart_upload_session_status_scan_status_release_final",
        columnList = "status, scan_status, quarantine_released_at, scan_finalized_at")
}, uniqueConstraints = {
    @UniqueConstraint(name = "uk_multipart_upload_session_owner_id_idempotency_key", columnNames = {"owner_id", "idempotency_key"})
})
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MultipartUploadSessionEntity {
    @Id
    @Column(comment = "업로드 세션 ID")
    private UUID id;

    @Column(nullable = false, comment = "업로드 소유자 회원 ID (외부 FK: auth-service member.id)")
    private long ownerId;

    @Column(nullable = false, comment = "소유자별 세션 생성 멱등 키")
    private UUID idempotencyKey;

    @Column(nullable = false, length = 32, comment = "세션 생성 시 선언한 MIME")
    private String contentType;

    @Column(nullable = false, comment = "파일 예약 크기(바이트)")
    private long contentLength;

    @Column(nullable = false, comment = "마지막 조각을 제외한 업로드 조각 크기(바이트)")
    private long partSize;

    @Column(nullable = false, comment = "세션 만료 시각")
    private Instant expiresAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, comment = "업로드 상태")
    private MultipartUploadStatus status;

    @Column(length = 1024, comment = "격리 저장소 multipart 업로드 ID")
    private String uploadId;

    @Column(nullable = false, length = 6144, comment = "조각별 고정 SHA-256 체크섬과 주소 발급 횟수")
    private String pinnedParts;

    @Column(comment = "원격 작업 lease 토큰")
    private UUID leaseToken;

    @Column(comment = "원격 작업 lease 만료 시각")
    private Instant leaseUntil;

    @Enumerated(EnumType.STRING)
    @Column(length = 16, comment = "정리 성공 시 전이할 상태")
    private MultipartUploadStatus cleanupTarget;

    @Column(nullable = false, comment = "저장소 조립 호출이 시작됐는지 여부")
    private boolean completionAttempted;

    @Column(comment = "업로드 조립 트랜잭션과 함께 저장된 검사 요청 이벤트 ID")
    private UUID scanRequestEventId;

    @Enumerated(EnumType.STRING)
    @Column(length = 16, comment = "비공개 승인본 검증 또는 격리 거부 결과")
    private MultipartUploadScanStatus scanStatus;

    @Column(length = 128, comment = "동일한 검사 결과 재전달과 충돌을 구분하는 값")
    private String scanResultFingerprint;

    @Column(length = 64, comment = "비공개 승인본의 검증된 전체 SHA-256")
    private String approvedSha256;

    @Column(length = 256, comment = "비공개 승인본을 검증할 때의 ETag")
    private String approvedEtag;

    @Column(length = 1024, comment = "비공개 승인본을 검증할 때의 스토리지 버전 ID")
    private String approvedVersionId;

    @Column(comment = "검사 결과 확정 시각")
    private Instant scanFinalizedAt;

    @Column(comment = "격리 원본이 사라진 것이 확인된 시각")
    private Instant quarantineReleasedAt;

    @ColumnDefault("false")
    @Column(nullable = false, comment = "원본 스토리지 버전의 고정이 필요한 세션 여부")
    private boolean versionedSourceRequired;

    @Column(comment = "조립 응답에서 확인한 격리 원본 스토리지 버전 ID")
    private UUID sourceVersionId;

    @Column(length = 1024, comment = "조립 응답에서 확인한 격리 원본 ETag")
    private String sourceEtag;

    public MultipartUploadSessionEntity(MultipartUploadSession session) {
        id = session.getId();
        ownerId = session.getOwnerId();
        idempotencyKey = session.getIdempotencyKey();
        contentType = session.getContentType();
        contentLength = session.getContentLength();
        partSize = session.getPartSize();
        expiresAt = session.getExpiresAt();
        status = session.getStatus();
        uploadId = session.getUploadId();
        pinnedParts = session.getPinnedParts();
        leaseToken = session.getLeaseToken();
        leaseUntil = session.getLeaseUntil();
        cleanupTarget = session.getCleanupTarget();
        completionAttempted = session.isCompletionAttempted();
        scanRequestEventId = session.getScanRequestEventId();
        scanStatus = session.getScanStatus();
        scanResultFingerprint = session.getScanResultFingerprint();
        approvedSha256 = session.getApprovedSha256();
        approvedEtag = session.getApprovedEtag();
        approvedVersionId = session.getApprovedVersionId();
        scanFinalizedAt = session.getScanFinalizedAt();
        quarantineReleasedAt = session.getQuarantineReleasedAt();
        versionedSourceRequired = session.isVersionedSourceRequired();
        sourceVersionId = session.getSourceVersionId();
        sourceEtag = session.getSourceEtag();
    }

    public MultipartUploadSession toDomain() {
        return new MultipartUploadSession(id, ownerId, idempotencyKey, contentType, contentLength, partSize, expiresAt,
            status, uploadId, pinnedParts, leaseToken, leaseUntil, cleanupTarget, completionAttempted,
            scanRequestEventId, scanStatus, scanResultFingerprint, approvedSha256, approvedEtag, approvedVersionId, scanFinalizedAt,
            quarantineReleasedAt, versionedSourceRequired, sourceVersionId, sourceEtag);
    }
}
