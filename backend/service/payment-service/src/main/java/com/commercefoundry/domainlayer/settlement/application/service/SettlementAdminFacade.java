package com.commercefoundry.domainlayer.settlement.application.service;

import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementDayAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementMismatchAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.presenter.SettlementAdminPresenter;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementDayAdminUseCase;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementMismatchAdminUseCase;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminQueryProcessor;
import com.commercefoundry.persistence.dto.PageResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 어드민 정산 조회 (#219 PR3a). 외부 I/O 가 없는 읽기라 Facade 에 읽기 전용 트랜잭션을 건다. */
@Service
@RequiredArgsConstructor
public class SettlementAdminFacade implements SettlementDayAdminUseCase, SettlementMismatchAdminUseCase {

    private final SettlementAdminQueryProcessor queryProcessor;
    private final SettlementAdminPresenter presenter;

    /** 질의 한 번(최대 92행)이라 기본 격리면 충분하다. */
    @Override
    @Transactional(readOnly = true)
    public List<SettlementDayAdminItem> search(SettlementDaySearchCommand command) {
        return presenter.toDayItems(queryProcessor.searchDays(command));
    }

    /** 목록과 count 사이에 대사가 불일치를 바꿔도 같은 스냅숏에서 읽는다 — 어드민 결제 목록과 같은 방식이다. */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResponse<SettlementMismatchAdminItem> search(SettlementMismatchSearchCommand command) {
        return presenter.toMismatchPage(queryProcessor.searchMismatches(command));
    }
}
