package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.MemberOrderObservationInternalResponse;

/** 회원 범위 주문 · 클레임 상태 관측 (#884 BE-2) — auth-service 가 회원 탈퇴 전 사실을 읽는다. 판정은 하지 않는다. */
public interface MemberOrderObservationInternalUseCase {

    MemberOrderObservationInternalResponse observe(long memberId);
}
