package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductDetailImageReplacementInternalResponse;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductDetailImageSourcesInternalResponse;
import com.commercefoundry.domainlayer.product.adapter.in.internal.presenter.ProductDetailImageInternalPresenter;
import com.commercefoundry.domainlayer.product.application.command.ProductDetailImageReplacementCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.info.ProductDetailImageReplacementInfo;
import com.commercefoundry.domainlayer.product.application.port.in.ProductDetailImageInternalUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageBodyRewriteProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductHeaderUpdateProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductLookupProcessor;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 등록된 상품 본문의 외부 이미지를 승인된 관리 이미지로 바꾼다 (#678, 호출자 operations-service, {@code migration-guide.md} D5).
 *
 * <p>스토리지 읽기가 섞이므로 트랜잭션을 걸지 않는다({@code NOT_SUPPORTED}) — 짧은 읽기 트랜잭션으로 상품을 읽고, 트랜잭션 밖에서 관리 객체를 확인한 뒤,
 * 짧은 쓰기 트랜잭션에서 버전을 다시 확인하고 저장한다. 확인하는 동안 DB 커넥션을 잡지 않는다.
 *
 * <p>체크포인트는 상품 버전이다. 어드민 수정과 겹치면 늦은 쪽이 409 {@code PRODUCT_010} 을 받는다. 행위자가 없는 서비스 호출이라 어드민 감사는 남기지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class ProductDetailImageInternalFacade implements ProductDetailImageInternalUseCase {

    private final PlatformTransactionManager transactionManager;
    private final ProductLookupProcessor productLookupProcessor;
    private final ProductDetailImageBodyRewriteProcessor productDetailImageBodyRewriteProcessor;
    private final ProductHeaderUpdateProcessor productHeaderUpdateProcessor;
    private final ProductDetailImageInternalPresenter productDetailImageInternalPresenter;

    @Override
    public ProductDetailImageSourcesInternalResponse getSources(long productId) {
        productDetailImageBodyRewriteProcessor.requireAvailable();
        return productDetailImageInternalPresenter.toResponse(productDetailImageBodyRewriteProcessor.collectSources(read(productId)));
    }

    /** 교체가 0건이면 저장하지 않고 버전도 그대로다. 저장한 요청을 다시 보내면 버전이 달라 409 다 — 새 버전으로 같은 승인을 보내면 0건이다. */
    @Override
    public ProductDetailImageReplacementInternalResponse replace(ProductDetailImageReplacementCommand command) {
        productDetailImageBodyRewriteProcessor.requireAvailable();
        Product product = read(command.productId());
        if (product.version() != command.version()) {
            throw new ProductException(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT);
        }
        var rewritten = productDetailImageBodyRewriteProcessor.rewrite(product, command.approvals());
        long version = rewritten.replacedReferences() == 0 ? command.version() : save(command, rewritten);
        return productDetailImageInternalPresenter.toResponse(new ProductDetailImageReplacementInfo(command.productId(), version,
            rewritten.replacedReferences(), rewritten.replacedImages(), rewritten.unresolvedReferences(), rewritten.unconfirmedReferences(),
            rewritten.sanitized()));
    }

    private Product read(long productId) {
        TransactionTemplate transaction = transaction();
        transaction.setReadOnly(true);
        Product product = transaction.execute(status -> productLookupProcessor.findAllIncludingHidden(List.of(productId)).get(productId));
        if (product == null || product.isDeleted()) {
            throw new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT);
        }
        return product;
    }

    private long save(ProductDetailImageReplacementCommand command, ProductDetailImageBodyRewriteProcessor.Rewritten rewritten) {
        long version = transaction().execute(status -> productHeaderUpdateProcessor.replaceDescriptions(
            command.productId(), command.version(), rewritten.html(), rewritten.htmlEn()));
        log.info("product detail images replaced. productId={}, version={}, replaced={}, unresolved={}, unconfirmed={}, sanitized={}",
            command.productId(), version, rewritten.replacedReferences(), rewritten.unresolvedReferences(),
            rewritten.unconfirmedReferences(), rewritten.sanitized());
        return version;
    }

    private TransactionTemplate transaction() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setTimeout(ProductAdminFacade.LOCKING_TIMEOUT_SECONDS);
        return transaction;
    }
}
