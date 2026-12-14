package com.commercefoundry.domainlayer.cart.application.service;

import com.commercefoundry.domainlayer.cart.adapter.in.internal.dto.response.CartAbandonmentEligibilityInternalResponse;
import com.commercefoundry.domainlayer.cart.adapter.in.internal.presenter.CartAbandonmentEligibilityInternalPresenter;
import com.commercefoundry.domainlayer.cart.application.exception.CartErrorCode;
import com.commercefoundry.domainlayer.cart.application.exception.CartException;
import com.commercefoundry.domainlayer.cart.application.port.in.CartAbandonmentEligibilityInternalUseCase;
import com.commercefoundry.domainlayer.cart.application.service.processor.CartAbandonmentProcessor;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Service
@RequiredArgsConstructor
public class CartAbandonmentEligibilityInternalFacade implements CartAbandonmentEligibilityInternalUseCase {

    private final CartAbandonmentProcessor processor;
    private final CartAbandonmentEligibilityInternalPresenter presenter;

    @Override
    public CartAbandonmentEligibilityInternalResponse check(long memberId, UUID expectedGeneration) {
        boolean eligible;
        // 조회 트랜잭션 시작과 종료의 실패도 같은 오류로 번역한다.
        try {
            eligible = processor.findActiveGeneration(memberId).filter(expectedGeneration::equals).isPresent();
        } catch (DataAccessException | TransactionException exception) {
            throw new CartException(CartErrorCode.CART_ABANDONMENT_ELIGIBILITY_UNAVAILABLE, exception);
        }
        return presenter.toResponse(eligible);
    }
}
