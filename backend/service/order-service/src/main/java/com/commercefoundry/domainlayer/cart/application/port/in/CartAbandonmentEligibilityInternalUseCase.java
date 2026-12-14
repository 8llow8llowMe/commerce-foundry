package com.commercefoundry.domainlayer.cart.application.port.in;

import com.commercefoundry.domainlayer.cart.adapter.in.internal.dto.response.CartAbandonmentEligibilityInternalResponse;
import java.util.UUID;

public interface CartAbandonmentEligibilityInternalUseCase {

    CartAbandonmentEligibilityInternalResponse check(long memberId, UUID expectedGeneration);
}
