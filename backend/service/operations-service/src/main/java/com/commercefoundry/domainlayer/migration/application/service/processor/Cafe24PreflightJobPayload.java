package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import java.util.UUID;

/** 비공개 입력을 다시 읽는 데 필요한 식별자와 등록 시 고정한 스냅숏. */
record Cafe24PreflightJobPayload(long memberId, UUID sourceId, Cafe24PreflightEncoding encoding, long contentLength, String eTag) {

    @Override
    public String toString() {
        return "Cafe24PreflightJobPayload";
    }
}
