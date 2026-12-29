package com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.dto.response.MultipartUploadResponse;
import com.commercefoundry.domainlayer.multipartupload.application.model.MultipartUploadInfo;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class MultipartUploadAdminPresenter {

    public MultipartUploadResponse.Created created(MultipartUploadInfo info, boolean created) {
        return new MultipartUploadResponse.Created(session(info), created);
    }

    public MultipartUploadResponse.Session session(MultipartUploadInfo info) {
        return new MultipartUploadResponse.Session(info.sessionId().toString(), info.status().name(), info.contentType(), info.contentLength(),
            info.partSize(), info.partCount(), info.expiresAt(), info.scanStatus() == null ? null : info.scanStatus().name());
    }

    public MultipartUploadResponse.UploadedParts uploadedParts(List<MultipartUploadInfo.UploadedPart> parts) {
        return new MultipartUploadResponse.UploadedParts(parts.stream()
            .map(part -> new MultipartUploadResponse.UploadedPart(part.partNumber(), part.contentLength(), part.etag(), part.checksumSha256()))
            .toList());
    }

    public MultipartUploadResponse.PartTicket ticket(MultipartUploadInfo.PartTicket info) {
        return new MultipartUploadResponse.PartTicket(info.partNumber(), info.contentLength(), info.method(), info.uploadUrl(),
            info.headers(), info.expiresAt());
    }
}
