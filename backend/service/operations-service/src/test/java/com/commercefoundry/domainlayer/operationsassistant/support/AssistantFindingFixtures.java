package com.commercefoundry.domainlayer.operationsassistant.support;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.util.Set;

/** 탐지 설정 시험 값. */
public final class AssistantFindingFixtures {

    private AssistantFindingFixtures() {
    }

    /** 스캔이 켜져 있고 주어진 종류만 켜진 설정. 기준값은 모두 기본값이다. */
    public static AssistantFindingProperties enabled(Set<AssistantFindingType> types) {
        return new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null),
            new AssistantFindingProperties.OverdueFulfillment(types.contains(AssistantFindingType.OVERDUE_FULFILLMENT), null, null, null, null, null),
            new AssistantFindingProperties.UnresolvedReturn(types.contains(AssistantFindingType.UNRESOLVED_RETURN), null, null, null, null, null, null),
            new AssistantFindingProperties.PaymentUnknownStuck(types.contains(AssistantFindingType.PAYMENT_UNKNOWN_STUCK), null, null),
            new AssistantFindingProperties.RepeatedCancellation(types.contains(AssistantFindingType.REPEATED_CANCELLATION), null, null, null),
            new AssistantFindingProperties.HighValueOrder(types.contains(AssistantFindingType.HIGH_VALUE_ORDER), null, null, null, null),
            new AssistantFindingProperties.SharedShippingAddress(types.contains(AssistantFindingType.SHARED_SHIPPING_ADDRESS), null, null, null),
            new AssistantFindingProperties.PaymentFailureSpike(types.contains(AssistantFindingType.PAYMENT_FAILURE_SPIKE), null, null, null, null));
    }
}
