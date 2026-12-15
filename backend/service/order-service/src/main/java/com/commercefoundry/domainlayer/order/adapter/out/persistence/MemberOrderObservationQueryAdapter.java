package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.ClaimRepository;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.OrderRepository;
import com.commercefoundry.domainlayer.order.application.port.out.MemberOrderObservationQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberClaimStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberOrderStatusCountQueryResult;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/** 회원 범위 주문 · 클레임 상태 관측(#884 BE-2). 각 집계는 한 문장이고, 두 문장을 같은 스냅숏으로 묶는 트랜잭션은 Processor 가 연다. */
@Repository
@RequiredArgsConstructor
public class MemberOrderObservationQueryAdapter implements MemberOrderObservationQueryPort {

    private final OrderRepository orderRepository;
    private final ClaimRepository claimRepository;

    @Override
    public List<MemberOrderStatusCountQueryResult> countOrdersByStatus(long memberId) {
        return orderRepository.countByStatusOfMember(memberId);
    }

    @Override
    public List<MemberClaimStatusCountQueryResult> countClaimsByStatus(long memberId) {
        return claimRepository.countByStatusOfMember(memberId);
    }
}
