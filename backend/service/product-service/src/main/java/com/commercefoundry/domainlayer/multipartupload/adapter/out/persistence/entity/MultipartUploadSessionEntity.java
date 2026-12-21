package com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.entity;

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

@Entity
@Table(name = "multipart_upload_session", indexes = {
    @Index(name = "idx_multipart_upload_session_status_expires_at", columnList = "status, expires_at")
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
    }

    public MultipartUploadSession toDomain() {
        return new MultipartUploadSession(id, ownerId, idempotencyKey, contentType, contentLength, partSize, expiresAt,
            status, uploadId, pinnedParts, leaseToken, leaseUntil, cleanupTarget, completionAttempted);
    }
}
