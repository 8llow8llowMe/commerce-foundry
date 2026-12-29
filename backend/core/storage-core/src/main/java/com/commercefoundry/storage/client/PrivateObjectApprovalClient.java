package com.commercefoundry.storage.client;

import java.util.Optional;

/** 스토리지의 비공개 승인본과 격리 원본의 회수 여부를 검증한다. */
public interface PrivateObjectApprovalClient extends AutoCloseable {

    Optional<VerifiedObject> approve(String sourceKey, String destinationKey, long bytes, String contentType, String contentSha256);

    boolean confirmQuarantineRelease(String sourceKey, String approvedKey, long bytes, String contentType, Optional<ApprovalEvidence> evidence);

    @Override
    void close();

    record VerifiedObject(String etag, String versionId) {
    }

    record ApprovalEvidence(String sha256, String etag, String versionId) {
    }
}
