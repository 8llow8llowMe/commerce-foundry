package com.commercefoundry.domainlayer.job.domain.model;

/** 기존 종류의 관리 범위를 보존하고 재주문 설명 작업만 최초 요청자로 제한한다. */
public final class JobRequesterAccess {

    public static final String REORDER_EXPLANATION = "REORDER_EXPLANATION";

    private JobRequesterAccess() {
    }

    public static boolean isVisibleTo(String type, Long requestedByMemberId, Long adminMemberId) {
        return !REORDER_EXPLANATION.equals(type)
            || requestedByMemberId != null && requestedByMemberId.equals(adminMemberId);
    }
}
