package com.commercefoundry.domainlayer.multipartupload.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.ProductAdminAuditProcessor;
import com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.dto.response.MultipartUploadResponse;
import com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.presenter.MultipartUploadAdminPresenter;
import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadPartCommand;
import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadAdminUseCase;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadProcessor;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
// S3 왕복이 DB 트랜잭션에 참여하지 않도록 상태 저장만 별도 Processor에서 커밋한다.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class MultipartUploadAdminFacade implements MultipartUploadAdminUseCase {
    private final MultipartUploadProcessor processor;
    private final MultipartUploadAdminPresenter presenter;
    private final ProductAdminAuditProcessor audit;

    @Override
    public MultipartUploadResponse.Created create(long owner, String idempotencyKey, String contentType, long contentLength) {
        UUID sessionId = null;
        boolean succeeded = false;
        try {
            var result = processor.create(owner, idempotencyKey, contentType, contentLength);
            sessionId = result.info().sessionId();
            var response = presenter.created(result.info(), result.created());
            succeeded = true;
            return response;
        } finally {
            audit.multipartUploadCreated(owner, sessionId, succeeded);
        }
    }

    @Override
    public MultipartUploadResponse.Session get(long owner, UUID sessionId) {
        return presenter.session(processor.get(owner, sessionId));
    }

    @Override
    public MultipartUploadResponse.UploadedParts uploadedParts(long owner, UUID sessionId) {
        return presenter.uploadedParts(processor.uploadedParts(owner, sessionId));
    }

    @Override
    public MultipartUploadResponse.PartTicket issuePart(long owner, UUID sessionId, int part, String checksumSha256) {
        boolean succeeded = false;
        try {
            var response = presenter.ticket(processor.issuePart(owner, sessionId, part, checksumSha256));
            succeeded = true;
            return response;
        } finally {
            audit.multipartUploadPartIssued(owner, sessionId, succeeded);
        }
    }

    @Override
    public MultipartUploadResponse.Session complete(long owner, UUID sessionId, List<MultipartUploadPartCommand> parts) {
        boolean succeeded = false;
        try {
            var response = presenter.session(processor.complete(owner, sessionId, parts));
            succeeded = true;
            return response;
        } finally {
            audit.multipartUploadCompleted(owner, sessionId, succeeded);
        }
    }

    @Override
    public MultipartUploadResponse.Session cancel(long owner, UUID sessionId) {
        boolean succeeded = false;
        try {
            var response = presenter.session(processor.cancel(owner, sessionId));
            succeeded = true;
            return response;
        } finally {
            audit.multipartUploadCanceled(owner, sessionId, succeeded);
        }
    }

}
