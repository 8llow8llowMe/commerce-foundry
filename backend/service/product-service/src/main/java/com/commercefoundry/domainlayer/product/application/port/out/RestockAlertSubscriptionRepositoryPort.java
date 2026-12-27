package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.domain.model.RestockAlertSubscription;
import java.util.List;
import java.util.Optional;

public interface RestockAlertSubscriptionRepositoryPort {

    Optional<RestockAlertSubscription> findByMemberAndSku(long memberId, long skuId);

    /** 회원당 상한({@link RestockAlertSubscription#MAX_PER_MEMBER})에 드는 신청 수 — 삭제된 상품의 SKU 신청은 빼고 센다. */
    long countLimitedByMember(long memberId);

    List<RestockAlertSubscription> findAllByMemberAndProduct(long memberId, long productId);

    /** 새 신청을 바로 INSERT 한다. 같은 회원 × SKU 가 이미 있으면 유니크 키 위반으로 실패한다(동시 신청은 한쪽만 남는다). */
    RestockAlertSubscription insert(RestockAlertSubscription subscription);

    /** 없으면 아무것도 하지 않는다. */
    void delete(long memberId, long skuId);

    /** 한 회원의 신청을 모두 지우고 지운 수를 돌려준다(고객 탈퇴 정리). */
    int deleteAllByMember(long memberId);

    /** 한 SKU 의 신청 전부(아이디 순). 재입고 트리거가 재고 조정 트랜잭션 안에서 부른다. */
    List<RestockAlertSubscription> findAllBySku(long skuId);

    /** 발행한 신청을 지운다. 같은 트랜잭션에서 outbox 를 쓴 뒤 부른다 — 함께 커밋되거나 함께 롤백된다. */
    void deleteAll(List<Long> subscriptionIds);
}
