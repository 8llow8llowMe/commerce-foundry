package com.commercefoundry.domainlayer.multipartupload.application.port.in;

import com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.dto.response.MultipartUploadResponse;
import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadPartCommand;
import java.util.List;
import java.util.UUID;

public interface MultipartUploadAdminUseCase {

    MultipartUploadResponse.Created create(long owner, String idempotencyKey, String contentType, long contentLength);

    MultipartUploadResponse.Session get(long owner, UUID sessionId);

    MultipartUploadResponse.UploadedParts uploadedParts(long owner, UUID sessionId);

    MultipartUploadResponse.PartTicket issuePart(long owner, UUID sessionId, int part, String checksumSha256);

    MultipartUploadResponse.Session complete(long owner, UUID sessionId, List<MultipartUploadPartCommand> parts);

    MultipartUploadResponse.Session cancel(long owner, UUID sessionId);
}
