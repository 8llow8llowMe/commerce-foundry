package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.command.ProductHeaderUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.info.ProductAdminDetailInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Versioned header replacement; child records, prices and reservations are untouched. */
@Component
@RequiredArgsConstructor
public class ProductHeaderUpdateProcessor {

    private final ProductRepositoryPort productRepositoryPort;
    private final ProductAdminDetailProcessor productAdminDetailProcessor;

    @Transactional(propagation = Propagation.MANDATORY)
    public ProductAdminDetailInfo update(ProductHeaderUpdateCommand command, String sanitizedHtml) {
        return update(command, sanitizedHtml, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ProductAdminDetailInfo update(ProductHeaderUpdateCommand command, String sanitizedHtml, String sanitizedHtmlEn) {
        Product current = currentAt(command.productId(), command.version());
        productRepositoryPort.update(new Product(current.id(), current.categoryId(), command.name(), command.summary(), sanitizedHtml,
            command.saleStatus(), command.visible(), current.salePrice(), current.listPrice(), current.maxQuantityPerOrder(),
            current.customOrder(), current.customOrderNotice(), current.customOrderLeadTimeDays(), current.preorder(),
            current.expectedShipDate(), current.version(), current.deletedAt(), current.createdByMemberId(),
            retainedOrCleared(command.nameEn(), current.nameEn()), retainedOrCleared(command.summaryEn(), current.summaryEn()),
            retainedOrCleared(sanitizedHtmlEn, current.descriptionHtmlEn())));
        return productAdminDetailProcessor.getProduct(command.productId());
    }

    /**
     * 국문 상품명 · 요약 · 상세설명만 바꾼다 — AI 상품 초안의 기존 상품 적용(#797). 판매 상태 · 공개 여부 · 영문 칸 · 가격 등 나머지는 <b>이 트랜잭션에서 읽은 값</b>
     * 그대로 쓴다. 읽은 뒤 다른 수정이 끼어들면 저장의 {@code @Version} 조건이 막아 409 {@code PRODUCT_MODIFICATION_CONFLICT} 다 — 끼어든 값을 덮지 않는다.
     *
     * @param version 운영자가 보고 있던 상품 버전 — 다르면 409
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProductAdminDetailInfo replaceText(long productId, long version, String name, String summary, String sanitizedHtml) {
        Product current = currentAt(productId, version);
        productRepositoryPort.update(new Product(current.id(), current.categoryId(), name, summary, sanitizedHtml,
            current.saleStatus(), current.visible(), current.salePrice(), current.listPrice(), current.maxQuantityPerOrder(),
            current.customOrder(), current.customOrderNotice(), current.customOrderLeadTimeDays(), current.preorder(),
            current.expectedShipDate(), current.version(), current.deletedAt(), current.createdByMemberId(),
            current.nameEn(), current.summaryEn(), current.descriptionHtmlEn()));
        return productAdminDetailProcessor.getProduct(productId);
    }

    /**
     * 국문 · 영문 상세설명만 바꾼다 — 등록된 상품의 관리 이미지 교체(#678). 나머지 칸과 경합 처리는 {@link #replaceText} 와 같다.
     *
     * @param version 바꾼 본문의 원문을 읽은 상품 버전 — 다르면 409
     * @return 저장한 뒤의 상품 버전
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long replaceDescriptions(long productId, long version, String sanitizedHtml, String sanitizedHtmlEn) {
        Product current = currentAt(productId, version);
        productRepositoryPort.update(new Product(current.id(), current.categoryId(), current.name(), current.summary(), sanitizedHtml,
            current.saleStatus(), current.visible(), current.salePrice(), current.listPrice(), current.maxQuantityPerOrder(),
            current.customOrder(), current.customOrderNotice(), current.customOrderLeadTimeDays(), current.preorder(),
            current.expectedShipDate(), current.version(), current.deletedAt(), current.createdByMemberId(),
            current.nameEn(), current.summaryEn(), sanitizedHtmlEn));
        return find(productId).version();
    }

    private Product currentAt(long productId, long version) {
        Product current = find(productId);
        if (current.version() == null || current.version() != version) {
            throw new ProductException(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT);
        }
        return current;
    }

    private Product find(long productId) {
        return productRepositoryPort.findAllByIdsIncludingHidden(List.of(productId)).stream().findFirst()
            .filter(product -> !product.isDeleted())
            .orElseThrow(() -> new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));
    }

    private static String retainedOrCleared(String requested, String current) {
        return requested == null ? current : requested.isBlank() ? null : requested;
    }
}
