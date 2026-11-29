package com.commercefoundry.domainlayer.settlement.application.service.processor;

import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementMismatchAdminInfo;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchResolutionRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolutionRecord;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementTransitionException;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 어드민 정산 불일치 직접 해소 (#219 PR3b, {@code payment-guide.md} §10). 읽기 · 전이 · 저장 · 이력 추가가 한 트랜잭션이다 — 외부 호출(PG · 다른 서비스)이 없다.
 * 감사 줄은 Facade 가 이 트랜잭션이 끝난 뒤 쓴다.
 *
 * <p>읽은 뒤 재대사(또는 다른 운영자)가 같은 행을 먼저 바꿨으면 버전 확인 UPDATE 가 어긋나 409 {@code SETTLEMENT_007} 이다 — 잠금을 잡지 않으므로 재대사를 막지 않고,
 * 운영자는 목록을 다시 보고 판단한다. 해소 사유(자유 입력)는 저장하지만 <b>로그에 남기지 않는다</b> — 주문번호 · 개인정보가 섞일 수 있다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SettlementMismatchResolveProcessor {

    private final SettlementMismatchResolutionRepositoryPort resolutionPort;
    private final SnowflakeIdGenerator idGenerator;
    private final Clock clock;

    /**
     * 불일치를 직접 닫고 해소 이력 한 행을 더한다.
     *
     * @param note 앞뒤 공백을 뺀 해소 사유(요청 검증이 1~500자를 보장한다)
     * @return 닫힌 뒤의 불일치 — 결제키는 가려져 있다
     * @throws SettlementException 404 {@code SETTLEMENT_005} 없는 불일치 · 409 {@code SETTLEMENT_006} 이미 해결됨 · 409 {@code SETTLEMENT_007} 동시 수정
     */
    @Transactional
    public SettlementMismatchAdminInfo resolve(long mismatchId, long adminMemberId, String note) {
        SettlementMismatch current = resolutionPort.findMismatchById(mismatchId)
            .orElseThrow(() -> new SettlementException(SettlementErrorCode.MISMATCH_NOT_FOUND));
        SettlementMismatch resolved;
        try {
            resolved = current.resolveManually(adminMemberId, note, clock.instant());
        } catch (SettlementTransitionException exception) {
            throw new SettlementException(SettlementErrorCode.MISMATCH_ALREADY_RESOLVED);
        }
        SettlementMismatch saved = resolutionPort.saveManualResolution(resolved, SettlementMismatchResolutionRecord.of(idGenerator.generateId(), resolved));
        log.info("settlement mismatch resolved manually. mismatchId={}, type={}, adminMemberId={}", saved.id(), saved.type(), adminMemberId);
        return SettlementMismatchAdminInfo.from(saved);
    }
}
