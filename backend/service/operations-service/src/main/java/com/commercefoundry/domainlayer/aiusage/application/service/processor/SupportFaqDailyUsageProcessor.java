package com.commercefoundry.domainlayer.aiusage.application.service.processor;

import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageErrorCode;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException;
import com.commercefoundry.domainlayer.aiusage.application.info.SupportFaqDailyUsageInfo;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageDailyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.DailyCost;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.ModelCost;
import com.commercefoundry.global.properties.AiUsageProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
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
            || asOf.isBefore(FIRST_AS_OF) || asOf.isAfter(LAST_AS_OF)) {
            throw new AiUsageException(AiUsageErrorCode.INVALID_DAILY_WINDOW);
        }

        try {
            var groups = dailyCost.readSupportFaq(from, to, asOf).stream()
                .map(group -> new DailyCost(group.calledDate(), new ModelCost(
                    group.feature(), group.provider(), group.model(), group.costCurrency(), group.measuredTokens(),
                    group.settledCostMicros(), group.measuredCostMicros(), group.estimatedSettledCostMicros(), group.pendingEstimateMicros()
                )))
                .toList();
            return new SupportFaqDailyUsageInfo(from, to, properties.budget().zone(), asOf, groups);
        } catch (DataAccessException | TransactionException | ArithmeticException exception) {
            log.warn("Support FAQ daily usage read failed. causeType={}", exception.getClass().getSimpleName());
            throw new AiUsageException(AiUsageErrorCode.LEDGER_UNAVAILABLE);
        }
    }
}
