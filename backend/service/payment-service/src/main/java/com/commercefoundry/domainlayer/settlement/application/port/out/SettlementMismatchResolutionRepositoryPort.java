package com.commercefoundry.domainlayer.settlement.application.port.out;

import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolutionRecord;
import java.util.Optional;

/**
 * 운영자가 불일치를 직접 닫는 쓰기 (#219 PR3b). 호출자의 트랜잭션 안에서 돈다. 대사의 {@link SettlementMismatchRepositoryPort} 와 나눈 이유 —
 * 충돌의 뜻이 다르다(대사 쪽 충돌은 409 {@code SETTLEMENT_002}, 이쪽은 화면을 다시 봐야 하는 409 {@code SETTLEMENT_007}).
 */
public interface SettlementMismatchResolutionRepositoryPort {

    /** 아이디로 불일치 하나를 읽는다(상태 무관). 없으면 비어 있다. */
    Optional<SettlementMismatch> findMismatchById(long mismatchId);

    /**
     * 직접 닫은 불일치를 버전 확인 UPDATE 로 저장하고 flush 한 뒤, 해소 이력 한 행을 더한다(같은 트랜잭션). 이력은 불일치 저장이 성공한 다음에만 쓴다.
     *
     * @return 저장된 불일치(버전이 오른다)
     * @throws com.commercefoundry.domainlayer.settlement.application.exception.SettlementException 409 {@code SETTLEMENT_007} — 읽은 뒤 재대사 · 다른 운영자가
     *     같은 행을 먼저 바꿨다(버전 충돌 · 잠금 충돌). 아무것도 쓰지 않는다
     */
    SettlementMismatch saveManualResolution(SettlementMismatch resolved, SettlementMismatchResolutionRecord record);
}
