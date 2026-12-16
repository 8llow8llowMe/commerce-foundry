package com.commercefoundry.domainlayer.withdrawal.application.port.out;

import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult;

/** 회원 한 명의 주문 · 클레임 저장 상태 관측 (order-service, #884). 원격 호출이라 트랜잭션 밖에서 부른다. */
public interface MemberOrderObservationPort {

    /**
     * @throws WithdrawalException {@code WITHDRAWAL_CHECK_UNAVAILABLE} — 관측하지 못했거나 응답이 계약과 다르다. 빈 결과로 바꾸지 않는다
     */
    MemberOrderObservationQueryResult observe(long memberId);
}
