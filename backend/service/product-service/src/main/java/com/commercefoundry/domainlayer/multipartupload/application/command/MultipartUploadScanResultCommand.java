package com.commercefoundry.domainlayer.multipartupload.application.command;

import java.util.UUID;

public record MultipartUploadScanResultCommand(
    UUID sessionId, UUID sourceEventId, Decision decision, String reason, String sha256, long bytes, String contentType
) {
    public enum Decision {
        PASS, REJECT
    }

    public String fingerprint() {
        // 버전 1의 검증된 고정 필드만 사용한다. Worker 실행 회수는 결과가 같아도 달라질 수 있다.
        return decision == Decision.PASS ? "v1:PASS:" + sha256 + ":" + bytes + ":" + contentType : "v1:REJECT:" + reason;
    }
}
