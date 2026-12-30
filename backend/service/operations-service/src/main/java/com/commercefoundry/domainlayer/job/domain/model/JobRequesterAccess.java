package com.commercefoundry.domainlayer.job.domain.model;

import java.util.Set;

/** 목록·상세·다운로드·취소에서 최초 요청자로 접근을 제한하는 작업 종류. */
public final class JobRequesterAccess {

    public static final String REORDER_EXPLANATION = "REORDER_EXPLANATION";
    public static final String CAFE24_PRODUCT_PREFLIGHT = "CAFE24_PRODUCT_PREFLIGHT";
    public static final String ASSISTANT_SALES_QUESTION = "ASSISTANT_SALES_QUESTION";
    public static final String ASSISTANT_SALES_INQUIRY = "ASSISTANT_SALES_INQUIRY";
    public static final String ASSISTANT_FINDING_EXPLANATION = "ASSISTANT_FINDING_EXPLANATION";
    public static final Set<String> REQUESTER_ONLY_TYPES = Set.of(REORDER_EXPLANATION, CAFE24_PRODUCT_PREFLIGHT, ASSISTANT_SALES_QUESTION,
        ASSISTANT_SALES_INQUIRY, ASSISTANT_FINDING_EXPLANATION);

    private JobRequesterAccess() {
    }

    public static boolean isVisibleTo(String type, Long requestedByMemberId, Long adminMemberId) {
        return type == null || !REQUESTER_ONLY_TYPES.contains(type)
            || requestedByMemberId != null && requestedByMemberId.equals(adminMemberId);
    }
}
