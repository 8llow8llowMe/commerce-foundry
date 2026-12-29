package com.commercefoundry.domainlayer.multipartupload.application.port.in;

import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand;

public interface MultipartUploadScanResultEventUseCase {

    Outcome accept(MultipartUploadScanResultCommand result);

    enum Outcome {
        APPLIED, DUPLICATE, UNTRACKED, CONFLICT
    }
}
