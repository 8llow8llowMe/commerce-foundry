package com.commercefoundry.domainlayer.multipartupload.application.port.out;

import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MultipartUploadSessionPort {

    boolean lockQuota();

    long environmentReservedBytes();

    long ownerReservedBytes(long ownerId);

    long ownerActiveSessions(long ownerId);

    Optional<MultipartUploadSession> find(UUID id, long ownerId);

    Optional<MultipartUploadSession> lockByIdempotency(long ownerId, UUID key);

    Optional<MultipartUploadSession> lock(UUID id);

    void save(MultipartUploadSession session);

    List<UUID> cleanupCandidates(Instant now, int limit);
    List<UUID> quarantineReleaseCandidates(Instant readyCutoff, Instant rejectedCutoff, Instant now, int limit);
}
