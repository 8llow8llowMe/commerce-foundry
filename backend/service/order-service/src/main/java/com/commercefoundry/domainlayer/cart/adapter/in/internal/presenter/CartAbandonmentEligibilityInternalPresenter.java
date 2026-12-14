package com.commercefoundry.domainlayer.cart.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.cart.adapter.in.internal.dto.response.CartAbandonmentEligibilityInternalResponse;
import org.springframework.stereotype.Component;

@Component
public class CartAbandonmentEligibilityInternalPresenter {

    public CartAbandonmentEligibilityInternalResponse toResponse(boolean eligible) {
        return new CartAbandonmentEligibilityInternalResponse(eligible);
    }
}
