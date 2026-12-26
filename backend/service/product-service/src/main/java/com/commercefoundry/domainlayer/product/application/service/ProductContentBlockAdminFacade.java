package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.ProductAdminAuditProcessor;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductContentBlocksAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.ProductAdminPresenter;
import com.commercefoundry.domainlayer.product.application.command.ProductContentBlocksUpdateCommand;
import com.commercefoundry.domainlayer.product.application.port.in.ProductContentBlockAdminUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductContentBlockProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 어드민 상품 상세 콘텐츠 블록 (#810). 외부 I/O 가 없어(정제는 메모리, 블록 이미지는 이미 올린 갤러리 이미지를 가리킬 뿐) Facade 에 트랜잭션을 건다.
 * 시간 상한은 같은 상품 행을 잠그는 다른 편집(맞춤 제작 · 옵션)과 같다.
 */
@Service
@RequiredArgsConstructor
public class ProductContentBlockAdminFacade implements ProductContentBlockAdminUseCase {

    private final ProductContentBlockProcessor productContentBlockProcessor;
    private final ProductAdminPresenter productAdminPresenter;
    private final ProductAdminAuditProcessor productAdminAuditProcessor;

    /** 감사는 트랜잭션 결과로 기록된다 — 응답 조립 뒤 커밋이 실패해도 {@code FAILURE} 다({@code AdminAuditLog}). */
    @Override
    @Transactional(timeout = ProductAdminFacade.LOCKING_TIMEOUT_SECONDS)
    public ProductContentBlocksAdminResponse replaceContentBlocks(ProductContentBlocksUpdateCommand command) {
        try {
            var info = productContentBlockProcessor.replace(command);
            productAdminAuditProcessor.productContentBlocksReplaced(command.actorMemberId(), command.productId(), true);
            return productAdminPresenter.toContentBlocksResponse(info);
        } catch (RuntimeException exception) {
            productAdminAuditProcessor.productContentBlocksReplaced(command.actorMemberId(), command.productId(), false);
            throw ProductWriteConflicts.translate(command.productId(), exception);
        }
    }
}
