package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.category.domain.model.CategoryTree;
import com.commercefoundry.domainlayer.product.application.command.ProductCreateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.info.ProductAdminDetailInfo;
import com.commercefoundry.domainlayer.product.domain.model.ProductImage;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 상품 등록의 "외부 복사 + 짧은 등록 트랜잭션" 단계 묶음 (#9 F2 에서 #19 로 Facade 밖으로 옮김). 어드민 등록 · AI 초안 적용 · 카페24 이관처럼
 * 여러 Facade 가 같은 생성 경로를 쓰는데 Facade 끼리 부르지 않으므로 Processor 로 둔다 ({@code architecture-guide.md} §3).
 *
 * <p>정제 · 구성 · 가격 판정 → 아이디 발급 → 이미지 복사(트랜잭션 밖) → 시간 상한이 있는 {@link TransactionTemplate}(첫 쓰기 훅 → 카테고리 잠금 → 등록) 순서다.
 * <b>트랜잭션을 걸지 않는다</b> — 저장소 복사를 기다리며 DB 커넥션을 쥐지 않고, 롤백이 확정됐을 때만 복사한 객체를 지우려면 {@code execute} 전후가
 * 트랜잭션 밖이어야 하기 때문이다. 호출하는 Facade 는 {@code NOT_SUPPORTED} 로 바깥 트랜잭션을 끊는다.
 *
 * <p>카테고리는 다른 컨텍스트라 이 Processor 가 직접 부르지 않는다 — Facade 가 잠금 함수({@code CategoryProcessor#getTreeForUpdate})를 넘기고, 여기서는
 * 돌려받은 domain model 만 등록에 넘긴다. 잠금을 시간 안에 얻지 못하면 409 · {@code PRODUCT_045} 다.
 */
@Component
@RequiredArgsConstructor
public class ProductCreationPipelineProcessor {

    /** 카테고리 잠금을 거는 등록 트랜잭션의 시간 상한(초) — {@code ProductAdminFacade} · {@code CategoryAdminFacade} 와 같다. */
    static final int REGISTRATION_TIMEOUT_SECONDS = 5;

    private final ProductDescriptionSanitizer productDescriptionSanitizer;
    private final ProductWriteProcessor productWriteProcessor;
    private final ProductCustomOrderProcessor productCustomOrderProcessor;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final ProductImageAttachmentProcessor productImageAttachmentProcessor;
    private final ProductRegistrationProcessor productRegistrationProcessor;
    private final PlatformTransactionManager transactionManager;

    /**
     * 상품을 등록한다. 반환은 등록 트랜잭션이 커밋된 뒤다 — 감사 · 응답 조립은 호출한 Facade 가 한다.
     *
     * @param firstWriteInTransaction 등록 트랜잭션 안에서 카테고리 잠금 전에 먼저 할 쓰기(상품 아이디를 받는다). 상품 등록은 없고, 초안 적용은 초안 전이다
     * @param lockCategories          등록 트랜잭션 안에서 카테고리 트리를 잠가 돌려주는 함수 — Facade 가 카테고리 컨텍스트 Processor 로 넘긴다
     */
    public Result create(ProductCreateCommand command, LongConsumer firstWriteInTransaction, Supplier<CategoryTree> lockCategories) {
        ProductDescriptionSanitizer.Result description = productDescriptionSanitizer.sanitize(command.descriptionHtml());
        productWriteProcessor.validate(command);
        productCustomOrderProcessor.validate(command.customOrder());
        List<Long> categoryIds = productWriteProcessor.displayCategoryIdsOf(command);
        long productId = snowflakeIdGenerator.generateId();
        List<ProductImage> images = productImageAttachmentProcessor.attach(productId, command);
        var commitStarted = new AtomicBoolean();
        var rolledBack = new AtomicBoolean();
        // 외부 I/O 전후를 제외한 DB 구간만 프로그램 방식으로 한정한다.
        TransactionTemplate registrationTransaction = new TransactionTemplate(transactionManager);
        registrationTransaction.setTimeout(REGISTRATION_TIMEOUT_SECONDS);
        try {
            ProductAdminDetailInfo info = registrationTransaction.execute(status -> {
                // 카테고리 잠금 자체가 실패해도 확정 롤백 후 보상할 수 있게 첫 동작으로 등록한다.
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        commitStarted.set(true);
                    }

                    // 커밋을 시작한 뒤의 실패는 연결이 끊겨도 ROLLED_BACK 으로 온다. 이미 커밋됐을 수 있어 확정 롤백으로 보지 않는다.
                    @Override
                    public void afterCompletion(int completion) {
                        if (completion == STATUS_ROLLED_BACK && !commitStarted.get()) {
                            rolledBack.set(true);
                        }
                    }
                });
                firstWriteInTransaction.accept(productId);
                CategoryTree lockedCategories = lockCategories.get();
                return productRegistrationProcessor.register(productId, command, description.html(), categoryIds, images, lockedCategories);
            });
            return new Result(productId, info, description.changed());
        } catch (RuntimeException exception) {
            // execute 가 트랜잭션 · connection 자원을 정리한 뒤 외부 삭제한다. 커밋 결과 불명에서는 표시가 없으므로 보존한다.
            if (rolledBack.get()) {
                productImageAttachmentProcessor.cleanup(images.stream().map(ProductImage::storageKey).toList());
            }
            // 등록됐을 수도 있는 실패를 "다시 시도"로 답하면 같은 상품이 두 번 등록된다. 결과를 모르는 실패는 원래 예외로 둔다.
            if (commitStarted.get()) {
                throw exception;
            }
            if (exception instanceof QueryTimeoutException || exception instanceof TransactionTimedOutException
                || exception instanceof PessimisticLockingFailureException) {
                throw new ProductException(ProductErrorCode.CATEGORY_BUSY, exception);
            }
            throw exception;
        }
    }

    /**
     * 커밋된 등록 결과.
     *
     * @param productId          발급한 상품 아이디
     * @param info               등록 트랜잭션 안에서 읽은 상세
     * @param descriptionChanged 상세 HTML 을 정제하며 바꿨는지
     */
    public record Result(long productId, ProductAdminDetailInfo info, boolean descriptionChanged) {
    }
}
