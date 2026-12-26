package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.TransactionTimedOutException;

/** 상품 행을 기다리다 롤백된 쓰기를 500 이 아니라 409 {@code PRODUCT_010}(다시 조회한 뒤 시도)으로 답한다 (#1921). */
@Slf4j
final class ProductWriteConflicts {

    private ProductWriteConflicts() {
    }

    /**
     * 잠금 시간 초과 · 교착이면 버전 충돌로, 아니면 받은 예외 그대로 돌려준다.
     *
     * <p><b>트랜잭션 안에서만 부른다.</b> 커밋 전에 난 예외라야 롤백이 확실하다. 커밋 중의 시간 초과는 이미 커밋됐을 수 있어 바꾸지 않는다.
     */
    static RuntimeException translate(long productId, RuntimeException exception) {
        if (exception instanceof QueryTimeoutException || exception instanceof TransactionTimedOutException
            || exception instanceof PessimisticLockingFailureException) {
            log.warn("product write rolled back by lock or timeout. productId={}, exception={}", productId, exception.getClass().getSimpleName());
            return new ProductException(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT, exception);
        }
        return exception;
    }
}
