package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.SettlementDayRepository;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.custom.SettlementMismatchCustomRepository;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchSearchCriteria;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementAdminQueryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementDayAdminQueryResult;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementMismatchAdminQueryResult;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

/** 어드민 정산 조회 어댑터 (#219 PR3a). 읽기 전용이다 — 쓰기 어댑터({@code Settlement*RepositoryAdapter})의 409 변환 · 잠금과 섞지 않는다. */
@Component
@RequiredArgsConstructor
public class SettlementAdminQueryAdapter implements SettlementAdminQueryPort {

    private final SettlementDayRepository dayRepository;
    private final SettlementMismatchCustomRepository mismatchRepository;

    @Override
    public List<SettlementDayAdminQueryResult> findDays(LocalDate from, LocalDate to, CurrencyCode currency) {
        return dayRepository.findAllBySoldDateBetweenAndCurrencyOrderBySoldDateDesc(from, to, currency).stream()
            .map(entity -> new SettlementDayAdminQueryResult(entity.getSoldDate(), entity.getStatus(), entity.getItemCount(), entity.getPgAmountTotal(),
                entity.getFeeTotal(), entity.getPayOutTotal(), entity.getCurrency(), entity.getMismatchCount(), entity.getCollectedAt(),
                entity.getReconciledAt()))
            .toList();
    }

    @Override
    public Page<SettlementMismatchAdminQueryResult> searchMismatches(SettlementMismatchSearchCriteria criteria) {
        return mismatchRepository.search(criteria);
    }
}
