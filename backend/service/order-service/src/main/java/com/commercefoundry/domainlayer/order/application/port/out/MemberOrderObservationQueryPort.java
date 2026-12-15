package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.application.port.out.query.MemberClaimStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberOrderStatusCountQueryResult;
import java.util.List;

/** 회원 범위 주문 · 클레임 상태 관측(#884 BE-2) — 읽기 전용 집계다. 두 집계를 한 스냅숏으로 묶는 트랜잭션은 부르는 쪽이 연다. */
public interface MemberOrderObservationQueryPort {

    /** {@code orders.member_id} 가 이 회원인 주문의 저장 상태별 주문 수. 0 건 상태는 없다. */
    List<MemberOrderStatusCountQueryResult> countOrdersByStatus(long memberId);

    /** 이 회원 주문의 클레임을 (유형, 상태, REFUND_FAILED 일 때만 실패 코드)별로 센 수. 같은 주문의 여러 클레임은 각각 센다. 0 건 조합은 없다. */
    List<MemberClaimStatusCountQueryResult> countClaimsByStatus(long memberId);
}
