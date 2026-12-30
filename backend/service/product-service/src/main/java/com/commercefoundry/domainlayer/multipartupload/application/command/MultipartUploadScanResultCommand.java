package com.commercefoundry.domainlayer.multipartupload.application.command;

import java.util.UUID;

public record MultipartUploadScanResultCommand(
    UUID sessionId, UUID sourceEventId, Decision decision, String reason, String sha256, long bytes, String contentType, UUID sourceVersionId
) {
    public MultipartUploadScanResultCommand(UUID sessionId, UUID sourceEventId, Decision decision, String reason,
                                            String sha256, long bytes, String contentType) {
        this(sessionId, sourceEventId, decision, reason, sha256, bytes, contentType, null);
    }

    public enum Decision {
        PASS, REJECT
    }

    public String fingerprint() {
        // 원본 버전은 저장된 세션과 별도로 대조한다. 기존 판정 지문 형식은 유지한다.
        return decision == Decision.PASS ? "v1:PASS:" + sha256 + ":" + bytes + ":" + contentType : "v1:REJECT:" + reason;
    }
}
