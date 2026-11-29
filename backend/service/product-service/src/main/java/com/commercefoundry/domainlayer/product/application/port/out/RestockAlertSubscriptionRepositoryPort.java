package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.domain.model.RestockAlertSubscription;
import java.util.List;
import java.util.Optional;

public interface RestockAlertSubscriptionRepositoryPort {

    Optional<RestockAlertSubscription> findByMemberAndSku(long memberId, long skuId);

    long countByMember(long memberId);

    List<RestockAlertSubscription> findAllByMemberAndProduct(long memberId, long productId);

    /** 새 신청을 바로 INSERT 한다. 같은 회원 × SKU 가 이미 있으면 유니크 키 위반으로 실패한다(동시 신청은 한쪽만 남는다). */
    RestockAlertSubscription insert(RestockAlertSubscription subscription);

    /** 없으면 아무것도 하지 않는다. */
    void delete(long memberId, long skuId);
}
