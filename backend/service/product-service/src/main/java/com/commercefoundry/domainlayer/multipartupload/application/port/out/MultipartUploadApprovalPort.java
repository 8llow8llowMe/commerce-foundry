package com.commercefoundry.domainlayer.multipartupload.application.port.out;

import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession.ApprovedObject;
import java.util.Optional;

public interface MultipartUploadApprovalPort {

    Optional<ApprovedObject> approve(String sourceKey, String destinationKey, long expectedBytes, String contentType, String sha256);

    Optional<ApprovedObject> approveVersioned(MultipartUploadSession session, String sha256);

    boolean confirmQuarantineRelease(MultipartUploadSession session);
}
