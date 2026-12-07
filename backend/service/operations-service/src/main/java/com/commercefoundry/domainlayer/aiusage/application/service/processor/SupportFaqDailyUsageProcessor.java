package com.commercefoundry.domainlayer.aiusage.application.service.processor;

import com.commercefoundry.domainlayer.aiusage.application.command.SupportFaqDailyCostDay;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageErrorCode;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException;
import com.commercefoundry.domainlayer.aiusage.application.info.SupportFaqDailyUsageInfo;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageDailyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageDailyCostQueryResult;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.DailyCost;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.ModelCost;
import com.commercefoundry.global.properties.AiUsageProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Slf4j
@Service
@RequiredArgsConstructor
public class SupportFaqDailyUsageProcessor {

    private static final LocalDate FIRST_DATE = LocalDate.of(1, 1, 1);
    private static final LocalDate LAST_DATE = LocalDate.of(9999, 12, 31);
    private static final Instant FIRST_AS_OF = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant LAST_AS_OF = Instant.parse("9999-12-31T23:59:59.999999Z");
    private static final int MAX_DAYS = 31;

    private final AiUsageDailyCostQueryPort dailyCost;
    private final AiUsageProperties properties;

    public SupportFaqDailyUsageInfo read(LocalDate from, LocalDate to, Instant asOf) {
        long days = ChronoUnit.DAYS.between(from, to);
        if (days < 1 || days > MAX_DAYS || from.isBefore(FIRST_DATE) || to.isAfter(LAST_DATE)
            || invalidCutoff(asOf)) {
            throw new AiUsageException(AiUsageErrorCode.INVALID_DAILY_WINDOW);
        }

        var groups = readGroups(() -> dailyCost.readSupportFaq(from, to, asOf));
        return new SupportFaqDailyUsageInfo(from, to, properties.budget().zone(), asOf, groups);
    }

    public SupportFaqDailyUsageInfo.Batch readByDay(List<SupportFaqDailyCostDay> days) {
        if (days.isEmpty() || days.size() > MAX_DAYS) {
            throw new AiUsageException(AiUsageErrorCode.INVALID_DAILY_WINDOW);
        }

        var cutoffs = new TreeMap<LocalDate, Instant>();
        for (SupportFaqDailyCostDay day : days) {
            if (day.calledDate().isBefore(FIRST_DATE) || !day.calledDate().isBefore(LAST_DATE) || invalidCutoff(day.asOf())
                || cutoffs.putIfAbsent(day.calledDate(), day.asOf()) != null) {
                throw new AiUsageException(AiUsageErrorCode.INVALID_DAILY_WINDOW);
            }
        }
        if (ChronoUnit.DAYS.between(cutoffs.firstKey(), cutoffs.lastKey()) >= MAX_DAYS) {
            throw new AiUsageException(AiUsageErrorCode.INVALID_DAILY_WINDOW);
        }

        var groups = readGroups(() -> dailyCost.readSupportFaqByDay(cutoffs));
        return new SupportFaqDailyUsageInfo.Batch(properties.budget().zone(), cutoffs, groups);
    }

    private static boolean invalidCutoff(Instant asOf) {
        return asOf.isBefore(FIRST_AS_OF) || asOf.isAfter(LAST_AS_OF);
    }

    private List<DailyCost> readGroups(Supplier<List<AiUsageDailyCostQueryResult>> query) {
        try {
            return query.get().stream()
                .map(group -> new DailyCost(group.calledDate(), new ModelCost(
                    group.feature(), group.provider(), group.model(), group.costCurrency(), group.measuredTokens(),
                    group.settledCostMicros(), group.measuredCostMicros(), group.estimatedSettledCostMicros(), group.pendingEstimateMicros()
                )))
                .toList();
        } catch (DataAccessException | TransactionException | ArithmeticException exception) {
            log.warn("Support FAQ daily usage read failed. causeType={}", exception.getClass().getSimpleName());
            throw new AiUsageException(AiUsageErrorCode.LEDGER_UNAVAILABLE);
        }
    }
}
