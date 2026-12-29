package com.commercefoundry.domainlayer.multipartupload.application.model;

import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadScanStatus;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record MultipartUploadInfo(
    UUID sessionId, MultipartUploadStatus status, String contentType, long contentLength, long partSize, int partCount, Instant expiresAt,
    MultipartUploadScanStatus scanStatus
) {

    public static MultipartUploadInfo from(MultipartUploadSession session) {
        return new MultipartUploadInfo(session.getId(), session.getStatus(), session.getContentType(),
            session.getContentLength(), session.getPartSize(), session.partCount(), session.getExpiresAt(), session.getScanStatus());
    }

    public record UploadedPart(int partNumber, long contentLength, String etag, String checksumSha256) {
    }

    public record PartTicket(int partNumber, long contentLength, String method, String uploadUrl, Map<String, String> headers, Instant expiresAt) {
        @Override
        public String toString() {
            return "PartTicket[partNumber=" + partNumber + ", contentLength=" + contentLength + ", expiresAt=" + expiresAt + "]";
        }
    }
}
