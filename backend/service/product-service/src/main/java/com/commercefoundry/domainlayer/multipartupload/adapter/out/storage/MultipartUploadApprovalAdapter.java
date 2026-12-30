package com.commercefoundry.domainlayer.multipartupload.adapter.out.storage;

import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.STORAGE;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadScanStatus.READY;

import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadException;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadApprovalPort;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession.ApprovedObject;
import com.commercefoundry.storage.client.PrivateObjectApprovalClient;
import com.commercefoundry.storage.client.PrivateObjectApprovalClient.ApprovalEvidence;
import com.commercefoundry.storage.client.StorageException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MultipartUploadApprovalAdapter implements MultipartUploadApprovalPort {

    private final ObjectProvider<PrivateObjectApprovalClient> approvalClients;

    @Override
    public Optional<ApprovedObject> approve(String sourceKey, String destinationKey, long expectedBytes, String contentType, String sha256) {
        try {
            return client().approve(sourceKey, destinationKey, expectedBytes, contentType, sha256)
                .map(verified -> new ApprovedObject(verified.etag(), verified.versionId()));
        } catch (StorageException exception) {
            throw new MultipartUploadException(STORAGE, exception);
        }
    }

    @Override
    public Optional<ApprovedObject> approveVersioned(MultipartUploadSession session, String sha256) {
        try {
            var source = new PrivateObjectApprovalClient.SourceVersion(session.getSourceVersionId().toString(), session.getSourceEtag());
            return client().approve(session.objectKey(), session.approvedObjectKey(), session.getContentLength(), session.getContentType(), sha256, source)
                .map(verified -> new ApprovedObject(verified.etag(), verified.versionId()));
        } catch (StorageException exception) {
            throw new MultipartUploadException(STORAGE, exception);
        }
    }

    @Override
    public boolean confirmQuarantineRelease(MultipartUploadSession session) {
        var evidence = session.getScanStatus() == READY
            ? Optional.of(new ApprovalEvidence(session.getApprovedSha256(), session.getApprovedEtag(), session.getApprovedVersionId()))
            : Optional.<ApprovalEvidence>empty();
        try {
            return client().confirmQuarantineRelease(session.objectKey(), session.approvedObjectKey(), session.getContentLength(), session.getContentType(), evidence);
        } catch (StorageException exception) {
            throw new MultipartUploadException(STORAGE, exception);
        }
    }

    private PrivateObjectApprovalClient client() {
        var client = approvalClients.getIfAvailable();
        if (client == null) {
            throw new MultipartUploadException(STORAGE);
        }
        return client;
    }
}
