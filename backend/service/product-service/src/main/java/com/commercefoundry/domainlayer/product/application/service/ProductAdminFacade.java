package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.category.application.service.processor.CategoryProcessor;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item.ProductListAdminItem;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductCreateAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductDetailAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductImageUploadAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductHeaderUpdateAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.ProductAdminPresenter;
import com.commercefoundry.domainlayer.product.application.command.ProductPricingUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductAdminSearchCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCreateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCategoryUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductHeaderUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.port.in.ProductAdminUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductAdminDetailProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDeleteProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductCategoryUpdateProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductHeaderUpdateProcessor;
import com.commercefoundry.domainlayer.adminaudit.application.service.processor.ProductAdminAuditProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductAdminQueryProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDescriptionSanitizer;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductImageUploadProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductWriteProcessor;
import com.commercefoundry.persistence.dto.PageResponse;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 어드민 상품 관리. 카테고리는 카테고리 컨텍스트의 {@link CategoryProcessor} 용도별 메서드로만 받는다 ({@code architecture-guide.md} §3 컨텍스트 간 의존 규칙).
 * 조회는 외부 I/O 가 없어 Facade 에 읽기 전용 트랜잭션을 건다.
 *
 * <p><b>등록</b>(#9 F2)은 이미지 복사를 DB 트랜잭션 밖에서 끝내고 Facade 의 좁은 TransactionTemplate 에서만 카테고리 잠금과 등록을 묶는다.
 * 정제 · 구성 · 가격 판정을 잠금 전에 끝내고, {@link CategoryProcessor#getTreeForUpdate()} 로 카테고리 행을 잠가 존재를 본 뒤 저장한다 —
 * DB FK 가 없어 카테고리 삭제와 엇갈리면 지워진 카테고리를 가리키는 상품이 생기기 때문이다. 잠금을 시간 안에 얻지 못하면 409 · {@code PRODUCT_045} 다
 * (선례: {@code CategoryAdminFacade}).
 */
@Service
@RequiredArgsConstructor
public class ProductAdminFacade implements ProductAdminUseCase {

    /** 카테고리 잠금을 거는 등록 트랜잭션의 시간 상한(초) — {@code CategoryAdminFacade} 와 같다. */
    static final int LOCKING_TIMEOUT_SECONDS = 5;

    private final com.commercefoundry.persistence.util.SnowflakeIdGenerator snowflakeIdGenerator;
    private final com.commercefoundry.domainlayer.product.application.service.processor.ProductRegistrationProcessor productRegistrationProcessor;
    private final com.commercefoundry.domainlayer.product.application.service.processor.ProductImageAttachmentProcessor productImageAttachmentProcessor;
    private final PlatformTransactionManager transactionManager;
    private final CategoryProcessor categoryProcessor;
    private final ProductAdminQueryProcessor productAdminQueryProcessor;
    private final ProductAdminPresenter productAdminPresenter;
    private final ProductAdminDetailProcessor productAdminDetailProcessor;
    private final ProductWriteProcessor productWriteProcessor;
    private final ProductDescriptionSanitizer productDescriptionSanitizer;
    private final ProductImageUploadProcessor productImageUploadProcessor;
    private final ProductDeleteProcessor productDeleteProcessor;
    private final ProductHeaderUpdateProcessor productHeaderUpdateProcessor;
    private final ProductCategoryUpdateProcessor productCategoryUpdateProcessor;
    private final ProductAdminAuditProcessor productAdminAuditProcessor;
    private final com.commercefoundry.domainlayer.product.application.service.processor.ProductPricingUpdateProcessor productPricingUpdateProcessor;

    private final com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesPrepareProcessor productImagesPrepareProcessor;
    private final com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesUpdateProcessor productImagesUpdateProcessor;

    private final com.commercefoundry.domainlayer.product.application.service.processor.ProductOptionsUpdateProcessor productOptionsUpdateProcessor;
    private final com.commercefoundry.domainlayer.product.application.service.processor.ProductCustomOrderProcessor productCustomOrderProcessor;

    private final com.commercefoundry.domainlayer.product.application.service.processor.ProductFromDraftProcessor productFromDraftProcessor;
    private final com.commercefoundry.domainlayer.productdraft.application.service.processor.ProductDraftApplyProcessor productDraftApplyProcessor;

    @Override
    @Transactional(timeout = LOCKING_TIMEOUT_SECONDS)
    public ProductDetailAdminResponse updateOptions(com.commercefoundry.domainlayer.product.application.command.ProductOptionsUpdateCommand command) {
        try {
            var info = productOptionsUpdateProcessor.update(command);
            productAdminAuditProcessor.productOptionsReplaced(command.actorMemberId(), command.productId(), true);
            return productAdminPresenter.toDetailResponse(info);
        } catch (RuntimeException exception) {
            productAdminAuditProcessor.productOptionsReplaced(command.actorMemberId(), command.productId(), false);
            throw exception;
        }
    }

    @Override
    @Transactional(timeout = LOCKING_TIMEOUT_SECONDS)
    public ProductDetailAdminResponse updateCustomOrder(com.commercefoundry.domainlayer.product.application.command.ProductCustomOrderUpdateCommand command) {
        try {
            var info = productCustomOrderProcessor.update(command);
            productAdminAuditProcessor.productCustomOrderReplaced(command.actorMemberId(), command.productId(), true);
            return productAdminPresenter.toDetailResponse(info);
        } catch (RuntimeException exception) {
            productAdminAuditProcessor.productCustomOrderReplaced(command.actorMemberId(), command.productId(), false);
            throw exception;
        }
    }

    /** 외부 복사와 롤백 보상은 DB 트랜잭션 밖에서 실행하고, 버전 CAS와 연결 교체만 짧은 TransactionTemplate으로 묶는다. */
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ProductDetailAdminResponse updateImages(com.commercefoundry.domainlayer.product.application.command.ProductImagesUpdateCommand command) {
        List<com.commercefoundry.domainlayer.product.domain.model.ProductImage> copied = List.of();
        var rolledBack = new java.util.concurrent.atomic.AtomicBoolean();
        var auditRegistered = new java.util.concurrent.atomic.AtomicBoolean();
        com.commercefoundry.domainlayer.product.application.info.ProductAdminDetailInfo info;
        try {
            productImagesPrepareProcessor.prepare(command);
            copied = productImageAttachmentProcessor.attach(command.productId(), command.actorMemberId(), command.images().stream()
                .filter(i -> i.imageId() == null).map(i -> new com.commercefoundry.domainlayer.product.application.service.processor.ProductImageAttachmentProcessor.Input(
                    i.uploadKey(), i.imageType(), i.altText())).toList());
            var attachments = copied;
            var transaction = new TransactionTemplate(transactionManager);
            transaction.setTimeout(LOCKING_TIMEOUT_SECONDS);
            info = transaction.execute(status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int completion) {
                        if (completion == STATUS_ROLLED_BACK) rolledBack.set(true);
                    }
                });
                // Audit waits for actual completion and covers processor/commit failure once.
                productAdminAuditProcessor.productImagesReplaced(command.actorMemberId(), command.productId(), true);
                auditRegistered.set(true);
                return productImagesUpdateProcessor.update(command, attachments);
            });
        } catch (RuntimeException exception) {
            if (rolledBack.get()) productImageAttachmentProcessor.cleanup(copied.stream()
                .map(com.commercefoundry.domainlayer.product.domain.model.ProductImage::storageKey).toList());
            if (!auditRegistered.get()) productAdminAuditProcessor.productImagesReplaced(command.actorMemberId(), command.productId(), false);
            throw exception;
        }
        // Response failure after commit must never trigger object compensation.
        return productAdminPresenter.toDetailResponse(info);
    }

    @Override
    @Transactional(timeout = LOCKING_TIMEOUT_SECONDS)
    public ProductDetailAdminResponse updatePricing(ProductPricingUpdateCommand command) {
        try {
            var info = productPricingUpdateProcessor.update(command);
            productAdminAuditProcessor.productPricingReplaced(command.actorMemberId(), command.productId(), true);
            return productAdminPresenter.toDetailResponse(info);
        } catch (RuntimeException exception) {
            productAdminAuditProcessor.productPricingReplaced(command.actorMemberId(), command.productId(), false);
            throw exception;
        }
    }

    @Override
    @Transactional(timeout = LOCKING_TIMEOUT_SECONDS)
    public ProductDetailAdminResponse updateCategories(ProductCategoryUpdateCommand command) {
        try {
            var tree = categoryProcessor.getTreeForUpdate();
            var info = productCategoryUpdateProcessor.update(command, tree);
            productAdminAuditProcessor.productCategoriesReplaced(command.actorMemberId(), command.productId(), true);
            return productAdminPresenter.toDetailResponse(info);
        } catch (RuntimeException exception) {
            productAdminAuditProcessor.productCategoriesReplaced(command.actorMemberId(), command.productId(), false);
            if (exception instanceof QueryTimeoutException || exception instanceof TransactionTimedOutException
                || exception instanceof PessimisticLockingFailureException) {
                throw new ProductException(ProductErrorCode.CATEGORY_BUSY, exception);
            }
            throw exception;
        }
    }

    @Override
    @Transactional(timeout = LOCKING_TIMEOUT_SECONDS)
    public ProductHeaderUpdateAdminResponse updateHeader(ProductHeaderUpdateCommand command) {
        try {
            ProductDescriptionSanitizer.Result description = productDescriptionSanitizer.sanitize(command.descriptionHtml());
            ProductDescriptionSanitizer.Result descriptionEn = productDescriptionSanitizer.sanitize(command.descriptionHtmlEn());
            var info = productHeaderUpdateProcessor.update(command, description.html(), descriptionEn.html());
            productAdminAuditProcessor.productUpdated(command.actorMemberId(), command.productId(), true);
            return new ProductHeaderUpdateAdminResponse(productAdminPresenter.toDetailResponse(info), description.changed() || descriptionEn.changed());
        } catch (RuntimeException exception) {
            productAdminAuditProcessor.productUpdated(command.actorMemberId(), command.productId(), false);
            throw exception;
        }
    }

    /** Database-only deletion: read and versioned merge share one bounded transaction. */
    @Override
    @Transactional(timeout = LOCKING_TIMEOUT_SECONDS)
    public void delete(long productId, long actorMemberId) {
        try {
            productDeleteProcessor.delete(productId);
        } catch (RuntimeException exception) {
            productAdminAuditProcessor.productDeleted(actorMemberId, productId, false);
            throw exception;
        }
        productAdminAuditProcessor.productDeleted(actorMemberId, productId, true);
    }

    /** 로컬 서명이라 DB · 외부 호출이 없다 — 트랜잭션을 걸지 않는다. 감사 대상은 키의 토큰만이다(키 원문 · 서명 URL 은 싣지 않는다). */
    @Override
    public ProductImageUploadAdminResponse issueImageUpload(long memberId, String contentType, Long contentLength) {
        java.util.UUID token = null;
        boolean succeeded = false;
        try {
            var info = productImageUploadProcessor.issue(memberId, contentType, contentLength);
            token = com.commercefoundry.domainlayer.product.domain.model.ProductImageUploadKey.parse(info.uploadKey())
                .map(com.commercefoundry.domainlayer.product.domain.model.ProductImageUploadKey::token).orElse(null);
            var response = productAdminPresenter.toImageUploadResponse(info);
            succeeded = true;
            return response;
        } finally {
            productAdminAuditProcessor.productImageUploadIssued(memberId, token, succeeded);
        }
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ProductCreateAdminResponse create(ProductCreateCommand command) {
        // 트랜잭션 밖이라 감사는 바로 쓰인다 — 등록 트랜잭션이 커밋되면 성공(응답 조립 실패와 무관), 그 전 실패면 아직 없는 상품이라 대상 '-'
        var createdProductId = new java.util.concurrent.atomic.AtomicReference<Long>();
        try {
            return createInternal(command, createdProductId);
        } finally {
            Long created = createdProductId.get();
            productAdminAuditProcessor.productCreated(command.createdByMemberId(), created, created != null);
        }
    }

    private ProductCreateAdminResponse createInternal(ProductCreateCommand command, java.util.concurrent.atomic.AtomicReference<Long> createdProductId) {
        return createInternal(command, createdProductId, productId -> { });
    }

    /**
     * AI 상품 초안 적용 (#359 C2). 상품 등록과 같은 판정 · 이미지 복사 · 등록 트랜잭션을 거친다 — 다른 점은 등록 트랜잭션의 첫 쓰기로 초안 검토 대기 → 적용 전이를 두는 것이다
     * (초안 컨텍스트의 {@code ProductDraftApplyProcessor}, 같은 트랜잭션이라 상품 INSERT 와 함께 커밋 · 롤백된다).
     *
     * <p><b>재시도</b> — 검토한 생성 회차를 먼저 확인하고 검토 값의 hash 로 판정한다. 같은 회차와 같은 hash 면 적용한 상품을 그대로 돌려준다.
     * 동시 적용은 초안 행 {@code @Version} 으로 하나만 커밋되고, 진 쪽은 롤백(복사한 이미지 보상) 뒤 다시 읽어 같은 규칙으로 판정한다.
     * 초안 이미지가 그 사이 바뀌었으면(첨부의 {@code PRODUCT_032}) 운영자 문구 {@code PRODUCT_015}(409)로 바꾼다.
     */
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ProductCreateAdminResponse applyDraft(com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyCommand command) {
        boolean succeeded = false;
        try {
            ProductCreateAdminResponse response = applyDraftInternal(command);
            succeeded = true;
            return response;
        } finally {
            productAdminAuditProcessor.productDraftApplied(command.actorMemberId(), command.draftId(), succeeded);
        }
    }

    private ProductCreateAdminResponse applyDraftInternal(com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyCommand command) {
        ProductCreateCommand reviewed = command.reviewed();
        String requestHash = productFromDraftProcessor.requestHash(reviewed, command.imageAltTexts(), command.confirmedFacts());
        var draft = productDraftApplyProcessor.prepare(command.draftId(), command.generationNo(), command.confirmedFacts(), command.imageAltTexts().size());
        if (draft.application() != null) {
            return replayApplied(draft, requestHash, reviewed);
        }
        ProductCreateCommand create = productFromDraftProcessor.commandOf(reviewed, draft, command.imageAltTexts());
        try {
            return createInternal(create, new java.util.concurrent.atomic.AtomicReference<>(),
                productId -> productDraftApplyProcessor.markApplied(command.draftId(), command.generationNo(), productId, command.actorMemberId(), requestHash));
        } catch (ProductException exception) {
            if (exception.getErrorCode() == ProductErrorCode.IMAGE_UPLOAD_NOT_FOUND) {
                throw new ProductException(ProductErrorCode.DRAFT_IMAGE_CHANGED, exception);
            }
            throw exception;
        } catch (RuntimeException exception) {
            // 경합 후에도 검토 회차가 같을 때만, 먼저 커밋된 적용 결과를 재생할 수 있다.
            var current = productDraftApplyProcessor.current(command.draftId(), command.generationNo());
            if (current.application() != null) {
                return replayApplied(current, requestHash, reviewed);
            }
            throw exception;
        }
    }

    /** 적용한 초안의 재시도 — 같은 검토 값이면 만든 상품을 한 스냅숏으로 읽어 등록 응답 모양으로 돌려준다. 상세 HTML 정제 여부는 같은 본문을 다시 정제해 얻는다. */
    private ProductCreateAdminResponse replayApplied(com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraft applied, String requestHash,
        ProductCreateCommand reviewed) {
        productDraftApplyProcessor.requireSameRequest(applied, requestHash);
        var info = readSnapshot(applied.application().productId());
        return productAdminPresenter.toCreateResponse(info, productDescriptionSanitizer.sanitize(reviewed.descriptionHtml()).changed());
    }

    /**
     * AI 상품 초안의 기존 상품 적용 (#797). 상품 기본 정보 수정과 같은 버전 검사 · 정제를 거쳐 국문 상품명 · 요약 · 상세설명만 바꾼다 — 판매 상태 · 공개 여부 등
     * 나머지는 같은 트랜잭션에서 읽은 값 그대로다. 트랜잭션의 첫 쓰기가 초안 검토 대기 → 적용 전이라, 버전 충돌(409)이면 초안도 검토 대기로 남는다.
     *
     * <p><b>재시도</b> — 새 상품 적용(C2)과 같은 규칙이다. 같은 hash 면 상품을 다시 바꾸지 않고 지금 상품을 돌려주고, 다른 hash(다른 상품 · 다른 값 · 새 상품으로 적용함)는
     * 409 다. 동시 적용은 초안 행 {@code @Version} 으로 하나만 커밋되고, 진 쪽은 롤백 뒤 다시 읽어 같은 규칙으로 판정한다.
     * 잠금 순서는 초안 행 → 상품 행이고, 상품을 먼저 잠그고 초안을 잠그는 경로는 없다.
     */
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductHeaderUpdateAdminResponse applyDraftToProduct(
        com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyToProductCommand command) {
        boolean succeeded = false;
        try {
            var response = applyDraftToProductInternal(command);
            succeeded = true;
            return response;
        } finally {
            productAdminAuditProcessor.productDraftAppliedToProduct(command.actorMemberId(), command.draftId(), succeeded);
        }
    }

    private com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductHeaderUpdateAdminResponse applyDraftToProductInternal(
        com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyToProductCommand command) {
        String requestHash = productFromDraftProcessor.requestHash(command);
        var draft = productDraftApplyProcessor.prepareForProduct(command.draftId(), command.confirmedFacts());
        ProductDescriptionSanitizer.Result description = productDescriptionSanitizer.sanitize(command.descriptionHtml());
        if (draft.application() != null) {
            return replayAppliedToProduct(draft, requestHash, description);
        }
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setTimeout(LOCKING_TIMEOUT_SECONDS);
        try {
            var info = transaction.execute(status -> {
                productDraftApplyProcessor.markApplied(command.draftId(), command.productId(), command.actorMemberId(), requestHash);
                return productHeaderUpdateProcessor.replaceText(command.productId(), command.version(), command.name(), command.summary(), description.html());
            });
            return new com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductHeaderUpdateAdminResponse(
                productAdminPresenter.toDetailResponse(info), description.changed());
        } catch (RuntimeException exception) {
            // 동시 적용이 먼저 커밋했으면 그 결과로 판정한다 — 같은 검토 값이면 지금 상품, 다르면 409.
            var current = productDraftApplyProcessor.current(command.draftId());
            if (current.application() != null) {
                return replayAppliedToProduct(current, requestHash, description);
            }
            throw exception;
        }
    }

    private com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductHeaderUpdateAdminResponse replayAppliedToProduct(
        com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraft applied, String requestHash, ProductDescriptionSanitizer.Result description) {
        productDraftApplyProcessor.requireSameRequest(applied, requestHash);
        var info = readSnapshot(applied.application().productId());
        return new com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductHeaderUpdateAdminResponse(
            productAdminPresenter.toDetailResponse(info), description.changed());
    }

    /** 재생 응답 — 상품을 한 스냅숏으로 읽는다. */
    private com.commercefoundry.domainlayer.product.application.info.ProductAdminDetailInfo readSnapshot(long productId) {
        TransactionTemplate read = new TransactionTemplate(transactionManager);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        read.setTimeout(LOCKING_TIMEOUT_SECONDS);
        return read.execute(status -> productAdminDetailProcessor.getProduct(productId));
    }

    /**
     * @param firstWriteInTransaction 등록 트랜잭션 안에서 카테고리 잠금 전에 먼저 할 쓰기(상품 아이디를 받는다). 상품 등록은 없고, 초안 적용은 초안 전이다
     */
    private ProductCreateAdminResponse createInternal(ProductCreateCommand command, java.util.concurrent.atomic.AtomicReference<Long> createdProductId,
        java.util.function.LongConsumer firstWriteInTransaction) {
        ProductDescriptionSanitizer.Result description = productDescriptionSanitizer.sanitize(command.descriptionHtml());
        productWriteProcessor.validate(command);
        productCustomOrderProcessor.validate(command.customOrder());
        List<Long> categoryIds = productWriteProcessor.displayCategoryIdsOf(command);
        long productId = snowflakeIdGenerator.generateId();
        var images = productImageAttachmentProcessor.attach(productId, command);
        var rolledBack = new java.util.concurrent.atomic.AtomicBoolean();
        // 컨텍스트 간 조율은 Facade 책임이다. 외부 I/O 전후를 제외한 DB 구간만 프로그램 방식으로 한정한다.
        TransactionTemplate registrationTransaction = new TransactionTemplate(transactionManager);
        registrationTransaction.setTimeout(LOCKING_TIMEOUT_SECONDS);
        try {
            var info = registrationTransaction.execute(status -> {
                // 카테고리 잠금 자체가 실패해도 확정 롤백 후 보상할 수 있게 첫 동작으로 등록한다.
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int completion) {
                        if (completion == STATUS_ROLLED_BACK) {
                            rolledBack.set(true);
                        }
                    }
                });
                firstWriteInTransaction.accept(productId);
                var lockedCategories = categoryProcessor.getTreeForUpdate();
                return productRegistrationProcessor.register(productId, command, description.html(), categoryIds, images, lockedCategories);
            });
            createdProductId.set(productId);
            return productAdminPresenter.toCreateResponse(info, description.changed());
        } catch (RuntimeException exception) {
            // execute 가 트랜잭션 · connection 자원을 정리한 뒤 외부 삭제한다. 커밋 결과 불명에서는 표시가 없으므로 보존한다.
            if (rolledBack.get()) {
                productImageAttachmentProcessor.cleanup(images.stream()
                    .map(com.commercefoundry.domainlayer.product.domain.model.ProductImage::storageKey).toList());
            }
            if (exception instanceof QueryTimeoutException || exception instanceof TransactionTimedOutException
                || exception instanceof PessimisticLockingFailureException) {
                throw new ProductException(ProductErrorCode.CATEGORY_BUSY, exception);
            }
            throw exception;
        }
    }

    /** 상품과 자식 조회 사이의 수정 · 삭제가 섞이지 않게 같은 DB 스냅숏으로 읽는다. 외부 I/O 는 없다. */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProductDetailAdminResponse getProduct(long productId) {
        return productAdminPresenter.toDetailResponse(productAdminDetailProcessor.getProduct(productId));
    }

    /**
     * 카테고리 조건은 하위 카테고리까지 펼친다 — 고객 목록과 같고 숨긴 카테고리도 포함한다. 없는 아이디는 빈 집합이라 어댑터가 쿼리 없이 빈 페이지를 준다.
     *
     * <p>목록 · count · SKU 집계를 한 스냅숏으로 읽는다 — READ COMMITTED 면 문장마다 스냅숏이 달라, 그 사이 재고가 바뀌면 "품절" 필터로 고른 행이
     * "판매중" 으로 표시되거나 총계가 어긋날 수 있다. 읽기 전용이라 직렬화 실패가 없다 (어드민 재고 조회와 같은 이유).
     */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResponse<ProductListAdminItem> searchProducts(ProductAdminSearchCommand command) {
        Set<Long> categoryIds = command.categoryId() == null ? null : categoryProcessor.subtreeIdsOf(command.categoryId());
        return productAdminPresenter.toListPageResponse(productAdminQueryProcessor.search(command, categoryIds));
    }
}
