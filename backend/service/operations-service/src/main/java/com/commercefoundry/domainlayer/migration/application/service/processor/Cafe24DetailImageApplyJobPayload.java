package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort.Approval;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/**
 * 반영 작업 입력. 등록할 때 승인한 목록을 그대로 고정한다. 실행할 때 취득 결과를 다시 읽지 않는다. 주소와 비공개 키는 싣지 않는다.
 *
 * @param memberId 승인한 운영자
 * @param transferJobId 승인한 취득 작업. 비공개 원본의 위치를 여기서 정한다
 * @param requestKeySha256 같은 요청의 재전송과 같은 상품의 다른 요청을 가른다
 * @param stagedAt 취득 결과의 저장 시각. 보관 기간이 지났는지 실행할 때 다시 본다
 */
record Cafe24DetailImageApplyJobPayload(
    long memberId, long productId, long transferJobId, String requestKeySha256, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant stagedAt,
    List<Approval> approvals
) {

    static Cafe24DetailImageApplyJobPayload read(ObjectMapper mapper, String json) {
        Cafe24DetailImageApplyJobPayload payload;
        try {
            payload = json == null ? null : mapper.readerFor(Cafe24DetailImageApplyJobPayload.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES, DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT).readValue(json);
        } catch (JacksonException exception) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_APPLY_UNAVAILABLE);
        }
        if (payload == null || payload.memberId < 1 || payload.productId < 1 || payload.transferJobId < 1 || !payload.hasUsableApprovals()) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_APPLY_UNAVAILABLE);
        }
        return payload;
    }

    private boolean hasUsableApprovals() {
        return !approvals.isEmpty() && approvals.size() <= Cafe24DetailImageProperties.MAX_SOURCES_LIMIT && !approvals.contains(null)
            && approvals.stream().map(Approval::sourceSha256).distinct().count() == approvals.size();
    }

    @Override
    public String toString() {
        return "Cafe24DetailImageApplyJobPayload[productId=" + productId + ", transferJobId=" + transferJobId + ", approvals=" + approvals.size() + "]";
    }
}
