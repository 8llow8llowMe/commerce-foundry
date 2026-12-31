package com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.entity.MultipartUploadSessionEntity;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadScanStatus;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface MultipartUploadSessionRepository extends JpaRepository<MultipartUploadSessionEntity, UUID> {

    Optional<MultipartUploadSessionEntity> findByIdAndOwnerId(UUID id, long ownerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<MultipartUploadSessionEntity> findByOwnerIdAndIdempotencyKey(long ownerId, UUID idempotencyKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from MultipartUploadSessionEntity s where s.id = :id")
    Optional<MultipartUploadSessionEntity> findLocked(UUID id);

    @Query("""
        select coalesce(sum(s.contentLength), 0) from MultipartUploadSessionEntity s
        where s.status not in :released and (s.quarantineReleasedAt is null or s.scanStatus = :ready)
        """)
    long environmentReservedBytes(Set<MultipartUploadStatus> released, MultipartUploadScanStatus ready);

    @Query("""
        select coalesce(sum(s.contentLength), 0) from MultipartUploadSessionEntity s
        where s.ownerId = :ownerId and s.status not in :released and s.quarantineReleasedAt is null
        """)
    long ownerReservedBytes(long ownerId, Set<MultipartUploadStatus> released);

    long countByOwnerIdAndStatusIn(long ownerId, Set<MultipartUploadStatus> statuses);

    @Query("""
        select s.id from MultipartUploadSessionEntity s
        where s.status in :open and (s.expiresAt <= :now or s.status = :canceling)
        and (s.versionedSourceRequired = false
             or (s.completionAttempted = false and s.uploadId is not null and trim(s.uploadId) <> '')
             or (s.completionAttempted = true and s.sourceVersionId is not null and s.sourceEtag is not null))
        and (s.leaseUntil is null or s.leaseUntil <= :now)
        order by coalesce(s.leaseUntil, s.expiresAt), s.id
        """)
    List<UUID> findCleanupCandidates(Instant now, Set<MultipartUploadStatus> open, MultipartUploadStatus canceling, Pageable page);

    @Query("""
        select s.id from MultipartUploadSessionEntity s
        where s.status = :uploaded and s.quarantineReleasedAt is null and s.versionedSourceRequired = false
        and ((s.scanStatus = :ready and s.scanFinalizedAt <= :readyCutoff)
            or (s.scanStatus = :rejected and s.scanFinalizedAt <= :rejectedCutoff))
        and (s.leaseUntil is null or s.leaseUntil <= :now)
        order by coalesce(s.leaseUntil, s.scanFinalizedAt), s.id
        """)
    List<UUID> findQuarantineReleaseCandidates(MultipartUploadStatus uploaded, MultipartUploadScanStatus ready, Instant readyCutoff,
                                               MultipartUploadScanStatus rejected, Instant rejectedCutoff, Instant now, Pageable page);
}
