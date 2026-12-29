package com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence;

import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadScanStatus.READY;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadScanStatus.REJECTED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.UPLOADED;

import com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.entity.MultipartUploadSessionEntity;
import com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.repository.MultipartUploadQuotaRepository;
import com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.repository.MultipartUploadSessionRepository;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadSessionPort;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MultipartUploadSessionAdapter implements MultipartUploadSessionPort {
    private final MultipartUploadQuotaRepository quotas;
    private final MultipartUploadSessionRepository sessions;

    @Override
    public boolean lockQuota() {
        return quotas.lockSingleton().isPresent();
    }

    @Override
    public long environmentReservedBytes() {
        return sessions.environmentReservedBytes(MultipartUploadStatus.RELEASED, READY);
    }

    @Override
    public long ownerReservedBytes(long ownerId) {
        return sessions.ownerReservedBytes(ownerId, MultipartUploadStatus.RELEASED);
    }

    @Override
    public long ownerActiveSessions(long ownerId) {
        return sessions.countByOwnerIdAndStatusIn(ownerId, MultipartUploadStatus.OPEN);
    }

    @Override
    public Optional<MultipartUploadSession> find(UUID id, long ownerId) {
        return sessions.findByIdAndOwnerId(id, ownerId).map(MultipartUploadSessionEntity::toDomain);
    }

    @Override
    public Optional<MultipartUploadSession> lockByIdempotency(long ownerId, UUID key) {
        return sessions.findByOwnerIdAndIdempotencyKey(ownerId, key).map(MultipartUploadSessionEntity::toDomain);
    }

    @Override
    public Optional<MultipartUploadSession> lock(UUID id) {
        return sessions.findLocked(id).map(MultipartUploadSessionEntity::toDomain);
    }

    @Override
    public void save(MultipartUploadSession session) {
        sessions.save(new MultipartUploadSessionEntity(session));
    }

    @Override
    public List<UUID> cleanupCandidates(Instant now, int limit) {
        return sessions.findCleanupCandidates(now, MultipartUploadStatus.OPEN, MultipartUploadStatus.CANCELING, PageRequest.ofSize(limit));
    }

    @Override
    public List<UUID> quarantineReleaseCandidates(Instant readyCutoff, Instant rejectedCutoff, Instant now, int limit) {
        return sessions.findQuarantineReleaseCandidates(UPLOADED, READY, readyCutoff, REJECTED, rejectedCutoff, now, PageRequest.ofSize(limit));
    }
}
