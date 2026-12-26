package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.ProductAdminAuditProcessor;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductCurrencyPricesAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.ProductCurrencyPriceAdminPresenter;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand;
import com.commercefoundry.domainlayer.product.application.info.ProductCurrencyPricesInfo;
import com.commercefoundry.domainlayer.product.application.port.in.ProductCurrencyPriceAdminUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductCurrencyPriceQueryProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductCurrencyPriceUpdateProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 어드민 추가 통화 가격 (#20 B2). 외부 I/O 가 없어(product-service DB 하나) Facade 에 트랜잭션을 건다.
 * 시간 상한은 같은 상품 행을 잠그는 다른 편집(가격 · SKU · 옵션)과 같다.
 */
@Service
@RequiredArgsConstructor
public class ProductCurrencyPriceAdminFacade implements ProductCurrencyPriceAdminUseCase {

    private final ProductCurrencyPriceQueryProcessor productCurrencyPriceQueryProcessor;
    private final ProductCurrencyPriceUpdateProcessor productCurrencyPriceUpdateProcessor;
    private final ProductCurrencyPriceAdminPresenter productCurrencyPriceAdminPresenter;
    private final ProductAdminAuditProcessor productAdminAuditProcessor;

    /** 상품 · SKU · 가격행 네 문장을 한 스냅숏으로 읽는다. */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProductCurrencyPricesAdminResponse getCurrencyPrices(long productId) {
        return productCurrencyPriceAdminPresenter.toResponse(productCurrencyPriceQueryProcessor.get(productId));
    }

    /**
     * 감사는 트랜잭션 결과로 기록된다 — 응답 조립 뒤 커밋이 실패해도 {@code FAILURE} 다({@code AdminAuditLog}). 통화 · 금액은 싣지 않는다.
     * try 는 편집만 감싼다. 성공 감사 · 응답 조립을 안에 두면 그 뒤 실패가 {@code FAILURE} 를 한 줄 더 남긴다.
     */
    @Override
    @Transactional(timeout = ProductAdminFacade.LOCKING_TIMEOUT_SECONDS)
    public ProductCurrencyPricesAdminResponse updateCurrencyPrices(ProductCurrencyPricesUpdateCommand command) {
        ProductCurrencyPricesInfo info;
        try {
            info = productCurrencyPriceUpdateProcessor.update(command);
        } catch (RuntimeException exception) {
            productAdminAuditProcessor.productCurrencyPricesUpdated(command.actorMemberId(), command.productId(), false);
            throw ProductWriteConflicts.translate(command.productId(), exception);
        }
        productAdminAuditProcessor.productCurrencyPricesUpdated(command.actorMemberId(), command.productId(), true);
        return productCurrencyPriceAdminPresenter.toResponse(info);
    }
}
