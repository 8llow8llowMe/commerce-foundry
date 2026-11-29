package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.SettlementMismatchEntity;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.SettlementMismatchResolutionEntity;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.SettlementMismatchRepository;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.SettlementMismatchResolutionRepository;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchResolutionRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolutionRecord;
import com.commercefoundry.persistence.util.ConstraintViolations;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * 불일치 직접 해소 저장 (#219 PR3b). 읽은 뒤 재대사(또는 다른 운영자)가 같은 행을 먼저 바꿨으면 버전 확인 UPDATE 가 어긋나(또는 잠금 충돌) 409
 * {@code SETTLEMENT_007} 이다 — 이 호출에서 바로 드러나게 flush 하고, 해소 이력은 그 뒤에 쓰므로 충돌한 해소는 이력도 남기지 않는다.
 * 호출자(Processor)의 트랜잭션이 이 예외로 롤백된다.
 */
@Component
@RequiredArgsConstructor
public class SettlementMismatchResolutionRepositoryAdapter implements SettlementMismatchResolutionRepositoryPort {

    private final SettlementMismatchRepository mismatchRepository;
    private final SettlementMismatchResolutionRepository resolutionRepository;

    @Override
    public Optional<SettlementMismatch> findMismatchById(long mismatchId) {
        return mismatchRepository.findById(mismatchId).map(SettlementMismatchEntity::toDomain);
    }

    @Override
    public SettlementMismatch saveManualResolution(SettlementMismatch resolved, SettlementMismatchResolutionRecord record) {
        try {
            SettlementMismatchEntity saved = mismatchRepository.saveAndFlush(SettlementMismatchEntity.from(resolved));
            resolutionRepository.saveAndFlush(SettlementMismatchResolutionEntity.from(record));
            return saved.toDomain();
        } catch (OptimisticLockingFailureException | PessimisticLockingFailureException exception) {
            throw new SettlementException(SettlementErrorCode.MISMATCH_RESOLVE_CONFLICT);
        } catch (DataIntegrityViolationException exception) {
            // 사유 원문이 DB 오류 메시지에 실려 올라가지 않게 제약 이름만 남긴다
            throw new DataIntegrityViolationException("불일치 직접 해소 저장이 제약을 위반했습니다. constraint=%s".formatted(ConstraintViolations.constraintNameOf(exception)));
        }
    }
}
