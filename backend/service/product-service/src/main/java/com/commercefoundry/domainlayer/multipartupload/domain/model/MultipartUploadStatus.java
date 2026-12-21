package com.commercefoundry.domainlayer.multipartupload.domain.model;

import java.util.Set;

public enum MultipartUploadStatus {
    CREATING, UPLOADING, COMPLETING, CANCELING, UPLOADED, CANCELED, EXPIRED;

    public static final Set<MultipartUploadStatus> OPEN = Set.of(CREATING, UPLOADING, COMPLETING, CANCELING);
    public static final Set<MultipartUploadStatus> RELEASED = Set.of(CANCELED, EXPIRED);
}
