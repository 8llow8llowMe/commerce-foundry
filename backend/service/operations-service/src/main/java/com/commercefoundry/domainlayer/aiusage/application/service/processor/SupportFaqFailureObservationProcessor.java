package com.commercefoundry.domainlayer.aiusage.application.service.processor;

import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageErrorCode;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException;
import com.commercefoundry.domainlayer.aiusage.application.info.SupportFaqDailyFailureInfo;
import com.commercefoundry.domainlayer.aiusage.application.port.out.SupportFaqFailureObservationPort;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqDailyFailureObservation;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqFailureObservation;
import com.commercefoundry.global.properties.AiUsageProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Slf4j
@Service
@RequiredArgsConstructor
public class SupportFaqFailureObservationProcessor {
    private static final LocalDate FIRST_DATE = LocalDate.of(1, 1, 1);
    private static final LocalDate LAST_DATE = LocalDate.of(9999, 12, 31);
    private static final Instant LAST_AS_OF = Instant.parse("9999-12-31T23:59:59.999999Z");
    private static final int MAX_DAYS = 31;

    private final SupportFaqFailureObservationPort observation;
    private final AiUsageProperties properties;

    /** 예산 시간대 기준으로 관측 컷오프까지 끝난 호출일만 읽는다. */
    public SupportFaqFailureObservation read(LocalDate from, LocalDate to, Instant asOf) {
        Window window = window(from, to, asOf);
        return readLedger(() -> observation.readSupportFaqFailures(window.start(), window.end(), asOf));
    }

    /** {@link #read}와 같은 기간 · 같은 분류를 호출일마다 나눠 읽는다. 행이 없는 날도 0건으로 포함한다. */
    public List<SupportFaqDailyFailureObservation> readDaily(LocalDate from, LocalDate to, Instant asOf) {
        window(from, to, asOf);
        return readLedger(() -> observation.readSupportFaqDailyFailures(from, to, asOf));
    }

    /** {@link #readDaily}에 관측에 쓴 예산 시간대를 붙인다 — 호출자가 날짜 문자열을 같은 달력으로 대조할 수 있게 한다. */
    public SupportFaqDailyFailureInfo readDailyWindow(LocalDate from, LocalDate to, Instant asOf) {
        var days = readDaily(from, to, asOf);
        return new SupportFaqDailyFailureInfo(from, to, properties.budget().zone(), asOf, days);
    }

    private Window window(LocalDate from, LocalDate to, Instant asOf) {
        if (from == null || to == null || asOf == null || from.isBefore(FIRST_DATE) || to.isAfter(LAST_DATE)
            || !from.isBefore(to) || ChronoUnit.DAYS.between(from, to) > MAX_DAYS || asOf.isAfter(LAST_AS_OF)) {
            throw new AiUsageException(AiUsageErrorCode.INVALID_DAILY_WINDOW);
        }

        var zone = properties.budget().zone();
        Instant start = from.atStartOfDay(zone).toInstant();
        Instant end = to.atStartOfDay(zone).toInstant();
        if (asOf.isBefore(end)) {
            throw new AiUsageException(AiUsageErrorCode.INVALID_DAILY_WINDOW);
        }
        return new Window(start, end);
    }

    private static <T> T readLedger(Supplier<T> read) {
        try {
            return read.get();
        } catch (DataAccessException | TransactionException exception) {
            log.warn("Support FAQ failure observation failed. causeType={}", exception.getClass().getSimpleName());
            throw new AiUsageException(AiUsageErrorCode.LEDGER_UNAVAILABLE);
        }
    }

    private record Window(Instant start, Instant end) {
    }
}
