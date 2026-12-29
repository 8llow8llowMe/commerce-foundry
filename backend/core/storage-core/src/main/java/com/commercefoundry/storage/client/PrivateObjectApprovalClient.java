package com.commercefoundry.storage.client;

import java.util.Optional;

/** 스토리지의 비공개 승인본을 검증한다. 객체 읽기 주소를 발급하지 않는다. */
public interface PrivateObjectApprovalClient extends AutoCloseable {

    Optional<VerifiedObject> approve(String sourceKey, String destinationKey, long bytes, String contentType, String contentSha256);

    @Override
    void close();

    record VerifiedObject(String etag, String versionId) {
    }
}
