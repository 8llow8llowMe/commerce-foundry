package com.commercefoundry.domainlayer.withdrawal.adapter.out.client;

import com.commercefoundry.domainlayer.withdrawal.adapter.out.client.feign.MemberOrderObservationClient;
import com.commercefoundry.domainlayer.withdrawal.adapter.out.client.support.MemberOrderObservationInternalResponseSupport;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.MemberOrderObservationPort;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * order-service 회원 범위 주문 · 클레임 관측 어댑터 (#884 BE-3a). 호출은 {@link MemberOrderObservationInternalResponseSupport} 가 서킷으로 감싸고
 * 응답 계약을 본다 — 이 클래스는 호출을 넘기기만 한다.
 */
@Component
@RequiredArgsConstructor
public class MemberOrderObservationClientAdapter implements MemberOrderObservationPort {

    private final MemberOrderObservationClient memberOrderObservationClient;
    private final MemberOrderObservationInternalResponseSupport memberOrderObservationInternalResponseSupport;

    @Override
    public MemberOrderObservationQueryResult observe(long memberId) {
        return memberOrderObservationInternalResponseSupport.toObservationResult(
            memberOrderObservationInternalResponseSupport.call(() -> memberOrderObservationClient.getOrderObservation(memberId)));
    }
}
