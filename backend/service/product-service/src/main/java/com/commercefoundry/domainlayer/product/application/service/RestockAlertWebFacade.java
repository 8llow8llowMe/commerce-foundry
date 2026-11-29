package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.RestockAlertListResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.RestockAlertResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.presenter.RestockAlertWebPresenter;
import com.commercefoundry.domainlayer.product.application.port.in.RestockAlertWebUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.RestockAlertProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * 트랜잭션은 Processor 가 연다. 같은 회원 × SKU 동시 신청에서 진 쪽은 유니크 키 위반으로 그 트랜잭션이 롤백되므로,
 * 이 Facade 가 새 읽기 트랜잭션으로 이긴 신청을 읽어 같은 응답을 돌려준다(멱등).
 */
@Service
@RequiredArgsConstructor
public class RestockAlertWebFacade implements RestockAlertWebUseCase {

    private final RestockAlertProcessor processor;
    private final RestockAlertWebPresenter presenter;

    @Override
    public RestockAlertResponse subscribe(long memberId, long productId, long skuId) {
        try {
            return presenter.toResponse(processor.subscribe(memberId, productId, skuId));
        } catch (DataIntegrityViolationException concurrent) {
            return presenter.toResponse(processor.findSubscription(memberId, productId, skuId).orElseThrow(() -> concurrent));
        }
    }

    @Override
    public void cancel(long memberId, long productId, long skuId) {
        processor.cancel(memberId, skuId);
    }

    @Override
    public RestockAlertListResponse getSubscriptions(long memberId, long productId) {
        return presenter.toListResponse(processor.findSubscriptions(memberId, productId));
    }
}
