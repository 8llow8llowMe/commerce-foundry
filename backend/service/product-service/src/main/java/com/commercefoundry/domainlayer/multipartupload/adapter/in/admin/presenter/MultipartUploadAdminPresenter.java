package com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.dto.response.MultipartUploadResponse;
import com.commercefoundry.domainlayer.multipartupload.application.model.MultipartUploadInfo;
import org.springframework.stereotype.Component;

@Component
public class MultipartUploadAdminPresenter {

    public MultipartUploadResponse.Created created(MultipartUploadInfo info, boolean created) {
        return new MultipartUploadResponse.Created(session(info), created);
    }

    public MultipartUploadResponse.Session session(MultipartUploadInfo info) {
        return new MultipartUploadResponse.Session(info.sessionId().toString(), info.status().name(), info.contentType(), info.contentLength(),
            info.partSize(), info.partCount(), info.expiresAt());
    }

    public MultipartUploadResponse.PartTicket ticket(MultipartUploadInfo.PartTicket info) {
        return new MultipartUploadResponse.PartTicket(info.partNumber(), info.contentLength(), info.method(), info.uploadUrl(),
            info.headers(), info.expiresAt());
    }
}
