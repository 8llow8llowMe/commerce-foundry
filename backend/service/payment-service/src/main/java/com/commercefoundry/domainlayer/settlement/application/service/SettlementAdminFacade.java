package com.commercefoundry.domainlayer.settlement.application.service;

import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementDayAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementMismatchAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.presenter.SettlementAdminPresenter;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchResolveCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementMismatchAdminInfo;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementDayAdminUseCase;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementMismatchAdminUseCase;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminAuditProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminQueryProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementMismatchResolveProcessor;
import com.commercefoundry.persistence.dto.PageResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 어드민 정산 조회 (#219 PR3a) · 불일치 직접 해소 (#219 PR3b). 조회는 외부 I/O 가 없는 읽기라 메서드에 읽기 전용 트랜잭션을 건다.
 * 직접 해소는 Facade 에 트랜잭션을 걸지 않는다 — 쓰기 트랜잭션은 {@link SettlementMismatchResolveProcessor} 가 열고 닫으므로 감사 줄은 그 트랜잭션이
 * <b>끝난 뒤</b>(커밋 실패 · 롤백이면 FAILURE) 업무 결과로 한 곳에서 써진다 (order-service {@code ClaimAdminFacade} 와 같다).
 */
@Service
@RequiredArgsConstructor
public class SettlementAdminFacade implements SettlementDayAdminUseCase, SettlementMismatchAdminUseCase {

    private final SettlementAdminQueryProcessor queryProcessor;
    private final SettlementMismatchResolveProcessor resolveProcessor;
    private final SettlementAdminAuditProcessor auditProcessor;
    private final SettlementAdminPresenter presenter;

    /** 수집이 요약과 지급 예정일 집계 사이에 커밋되어도 두 질의는 같은 스냅숏을 읽는다. */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<SettlementDayAdminItem> search(SettlementDaySearchCommand command) {
        return presenter.toDayItems(queryProcessor.searchDays(command));
    }

    /** 목록과 count 사이에 대사가 불일치를 바꿔도 같은 스냅숏에서 읽는다 — 어드민 결제 목록과 같은 방식이다. */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResponse<SettlementMismatchAdminItem> search(SettlementMismatchSearchCommand command) {
        return presenter.toMismatchPage(queryProcessor.searchMismatches(command));
    }

    /**
     * 불일치를 직접 닫는다(트랜잭션 없음 — 위 설명). 성공 · 실패(404 · 409 · 그 밖의 오류) 모두 감사 한 줄을 남기고, 사유 원문은 어디에도 싣지 않는다.
     * 응답은 방금 저장한 불일치이므로 다시 읽지 않는다.
     */
    @Override
    public SettlementMismatchAdminItem resolve(SettlementMismatchResolveCommand command) {
        SettlementMismatchAdminInfo resolved;
        try {
            resolved = resolveProcessor.resolve(command.mismatchId(), command.adminMemberId(), command.reason());
        } catch (RuntimeException exception) {
            auditProcessor.mismatchResolved(command.adminMemberId(), command.mismatchId(), false);
            throw exception;
        }
        auditProcessor.mismatchResolved(command.adminMemberId(), command.mismatchId(), true);
        return presenter.toMismatchItem(resolved);
    }
}
