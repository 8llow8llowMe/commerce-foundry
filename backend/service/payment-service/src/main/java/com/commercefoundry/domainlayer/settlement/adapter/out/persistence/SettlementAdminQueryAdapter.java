package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.SettlementDayEntity;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.PgSettlementItemRepository;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.PgSettlementItemRepository.PayoutDateCount;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.SettlementDayRepository;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.custom.SettlementMismatchCustomRepository;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchSearchCriteria;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementAdminQueryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementDayAdminQueryResult;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementMismatchAdminQueryResult;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

/** 어드민 정산 조회 어댑터 (#219 PR3a). 읽기 전용이다 — 쓰기 어댑터({@code Settlement*RepositoryAdapter})의 409 변환 · 잠금과 섞지 않는다. */
@Component
@RequiredArgsConstructor
public class SettlementAdminQueryAdapter implements SettlementAdminQueryPort {

    private final SettlementDayRepository dayRepository;
    private final PgSettlementItemRepository itemRepository;
    private final SettlementMismatchCustomRepository mismatchRepository;

    @Override
    public List<SettlementDayAdminQueryResult> findDays(LocalDate from, LocalDate to, CurrencyCode currency) {
        List<SettlementDayEntity> days = dayRepository.findAllBySoldDateBetweenAndCurrencyOrderBySoldDateDesc(from, to, currency);
        List<LocalDate> collectedDates = days.stream()
            .filter(day -> day.getCollectedAt() != null)
            .map(SettlementDayEntity::getSoldDate)
            .toList();
        Map<LocalDate, List<PayoutDateCount>> countsBySoldDate = collectedDates.isEmpty() ? Map.of()
            : itemRepository.findPayoutDateCounts(collectedDates, currency).stream().collect(Collectors.groupingBy(PayoutDateCount::getSoldDate));

        return days.stream()
            .map(entity -> new SettlementDayAdminQueryResult(entity.getSoldDate(), entity.getStatus(), entity.getItemCount(), entity.getPgAmountTotal(),
                entity.getFeeTotal(), entity.getPayOutTotal(), entity.getCurrency(), entity.getMismatchCount(), entity.getCollectedAt(),
                entity.getReconciledAt(), payoutSchedule(entity, countsBySoldDate.getOrDefault(entity.getSoldDate(), List.of()))))
            .toList();
    }

    private static SettlementDayAdminQueryResult.PayoutSchedule payoutSchedule(SettlementDayEntity day, List<PayoutDateCount> counts) {
        // 거래키가 다른 매출일로 옮겨 갔으면 기존 매출일의 요약과 현재 거래 집합이 다를 수 있다.
        if (day.getCollectedAt() == null || counts.stream().mapToLong(PayoutDateCount::getItemCount).sum() != day.getItemCount()) {
            return null;
        }
        List<LocalDate> dates = counts.stream().map(PayoutDateCount::getPaidOutDate).filter(Objects::nonNull).sorted().toList();
        long undated = counts.stream().filter(count -> count.getPaidOutDate() == null).mapToLong(PayoutDateCount::getItemCount).sum();
        return new SettlementDayAdminQueryResult.PayoutSchedule(dates, Math.toIntExact(undated));
    }

    @Override
    public Page<SettlementMismatchAdminQueryResult> searchMismatches(SettlementMismatchSearchCriteria criteria) {
        return mismatchRepository.search(criteria);
    }
}
