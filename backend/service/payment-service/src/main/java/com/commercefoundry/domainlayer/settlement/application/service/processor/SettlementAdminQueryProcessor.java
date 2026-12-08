package com.commercefoundry.domainlayer.settlement.application.service.processor;

import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementDayAdminInfo;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementMismatchAdminInfo;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchSearchCriteria;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementAdminQueryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementDayAdminQueryResult;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCalendar;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementReconciliation;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

/**
 * 어드민 정산 조회 (#219 PR3a) — 기간 검증, 필터 번역, 결제키 가리기. 읽기만 하며 PG · 다른 서비스를 부르지 않고 저장하지 않는다.
 * 기간 규칙(시작 ≤ 끝 · 92일 이하 · 어제까지)은 서버 시계(KST 날짜)가 필요해 DTO 검증이 아니라 여기서 본다 — 코드는 {@code SETTLEMENT_111~113} 이다.
 */
@Component
@RequiredArgsConstructor
public class SettlementAdminQueryProcessor {

    private final SettlementAdminQueryPort queryPort;
    private final Clock clock;

    /** 기간 안의 KRW 매출일 요약. 행이 없는 날짜는 비워 둔다 — "아직 수집하지 않은 날"은 화면이 표시한다. */
    public List<SettlementDayAdminInfo> searchDays(SettlementDaySearchCommand command) {
        requireQueryPeriod(command.from(), command.to());
        return queryPort.findDays(command.from(), command.to(), SettlementReconciliation.CURRENCY).stream()
            .map(SettlementAdminQueryProcessor::toDayInfo)
            .toList();
    }

    /** 불일치 한 페이지. 기간은 둘 다 있거나 둘 다 없어야 한다. 결제키 원문은 여기서 가려 Info 로 넘긴다. */
    public Page<SettlementMismatchAdminInfo> searchMismatches(SettlementMismatchSearchCommand command) {
        if ((command.from() == null) != (command.to() == null)) {
            throw new SettlementException(SettlementErrorCode.QUERY_PERIOD_PAIR_REQUIRED);
        }
        if (command.from() != null) {
            requireQueryPeriod(command.from(), command.to());
        }
        SettlementMismatchSearchCriteria criteria = new SettlementMismatchSearchCriteria(
            command.status() == null ? null : SettlementMismatchStatus.valueOf(command.status().name()),
            command.type() == null ? null : SettlementMismatchType.valueOf(command.type().name()),
            command.from(), command.to(), command.page(), command.size());
        return queryPort.searchMismatches(criteria)
            .map(row -> new SettlementMismatchAdminInfo(row.id(), row.soldDate(), PgSettlementItem.maskPaymentKey(row.paymentKey()), row.paymentId(), row.type(),
                row.status(), row.resolution(), row.expectedAmount(), row.actualAmount(), row.currency(), row.detectedAt(), row.resolvedAt(),
                row.resolutionNote()));
    }

    private static SettlementDayAdminInfo toDayInfo(SettlementDayAdminQueryResult row) {
        SettlementDayAdminQueryResult.PayoutSchedule schedule = row.payoutSchedule();
        return new SettlementDayAdminInfo(row.soldDate(), row.status(), row.itemCount(), row.pgAmountTotal(), row.feeTotal(), row.payOutTotal(),
            row.currency(), row.mismatchCount(), row.collectedAt(), row.reconciledAt(),
            schedule == null ? null : new SettlementDayAdminInfo.PayoutSchedule(schedule.dates(), schedule.undatedItemCount()));
    }

    private void requireQueryPeriod(LocalDate from, LocalDate to) {
        if (!SettlementCalendar.validQueryPeriod(from, to)) {
            throw new SettlementException(SettlementErrorCode.QUERY_PERIOD_INVALID);
        }
        if (!SettlementCalendar.queryableUntil(to, SettlementCalendar.today(clock.instant()))) {
            throw new SettlementException(SettlementErrorCode.QUERY_PERIOD_NOT_PAST);
        }
    }
}
