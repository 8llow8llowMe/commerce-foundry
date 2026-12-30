package com.commercefoundry.domainlayer.multipartupload.application.service.processor;

import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.STORAGE;

import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand;
import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand.Decision;
import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadException;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadApprovalPort;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession.ApprovedObject;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MultipartUploadApprovalProcessor {
    private final MultipartUploadApprovalPort approvals;

    public Optional<ApprovedObject> verify(MultipartUploadSession session, MultipartUploadScanResultCommand result) {
        if (result.decision() != Decision.PASS || result.bytes() != session.getContentLength() || !session.getContentType().equals(result.contentType())) {
            return Optional.empty();
        }
        if (session.isVersionedSourceRequired()) {
            if (session.getSourceVersionId() == null || !session.getSourceVersionId().equals(result.sourceVersionId())
                || session.getSourceEtag() == null) {
                throw new MultipartUploadException(STORAGE);
            }
            return approvals.approveVersioned(session, result.sha256());
        }
        return approvals.approve(session.objectKey(), session.approvedObjectKey(), result.bytes(), result.contentType(), result.sha256());
    }

    public boolean confirmQuarantineRelease(MultipartUploadSession session) {
        return approvals.confirmQuarantineRelease(session);
    }
}
