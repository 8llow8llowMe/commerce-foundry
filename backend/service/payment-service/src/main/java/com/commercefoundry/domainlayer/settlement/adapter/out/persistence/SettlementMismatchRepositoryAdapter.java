package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.SettlementMismatchEntity;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.SettlementMismatchRepository;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.persistence.util.ConstraintViolations;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * 대사 불일치 저장 (#219). 다른 매출일의 대사가 같은 결제를 동시에 판정하면 — (결제키, 종류) 유니크 키 위반 · 버전 충돌 · 행 잠금 충돌(교착 40P01 · 잠금 대기 55P03) —
 * 409 {@code SETTLEMENT_002} 다. 호출자가 다시 부르면 새 트랜잭션에서 다시 판정한다.
 *
 * <p>잠금 순서를 (결제키, 종류)로 맞춘다 — 조회를 그 순서로 읽고(영속성 컨텍스트의 flush 순서가 된다), 저장도 그 순서로 넘긴다. 교착을 없애지는 못하고 줄인다 —
 * 남는 교착은 위 409 로 끝난다.
 */
@Component
@RequiredArgsConstructor
public class SettlementMismatchRepositoryAdapter implements SettlementMismatchRepositoryPort {

    private static final String PAYMENT_KEY_TYPE_CONSTRAINT = "uk_settlement_mismatch_payment_key_type";
    private static final Comparator<SettlementMismatch> LOCK_ORDER = Comparator.comparing(SettlementMismatch::paymentKey)
        .thenComparing(mismatch -> mismatch.type().name());

    private final SettlementMismatchRepository repository;

    @Override
    public List<SettlementMismatch> findByPaymentKeys(Collection<String> paymentKeys) {
        List<String> sortedKeys = paymentKeys.stream().distinct().sorted().toList();
        return InClauseChunks.query(sortedKeys, repository::findAllByPaymentKeyInOrderByPaymentKeyAscMismatchTypeAsc).stream()
            .map(SettlementMismatchEntity::toDomain)
            .toList();
    }

    @Override
    public List<SettlementMismatch> saveAll(Collection<SettlementMismatch> mismatches) {
        try {
            List<SettlementMismatchEntity> saved = repository.saveAll(mismatches.stream().sorted(LOCK_ORDER).map(SettlementMismatchEntity::from).toList());
            repository.flush();
            return saved.stream().map(SettlementMismatchEntity::toDomain).toList();
        } catch (OptimisticLockingFailureException | PessimisticLockingFailureException exception) {
            throw new SettlementException(SettlementErrorCode.RECONCILE_CONFLICT);
        } catch (DataIntegrityViolationException exception) {
            if (ConstraintViolations.violates(exception, PAYMENT_KEY_TYPE_CONSTRAINT)) {
                throw new SettlementException(SettlementErrorCode.RECONCILE_CONFLICT);
            }
            throw new DataIntegrityViolationException("대사 불일치 저장이 제약을 위반했습니다. constraint=%s".formatted(ConstraintViolations.constraintNameOf(exception)));
        }
    }
}
