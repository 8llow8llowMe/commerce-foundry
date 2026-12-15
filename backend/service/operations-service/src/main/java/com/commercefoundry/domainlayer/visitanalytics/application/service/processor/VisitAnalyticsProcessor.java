package com.commercefoundry.domainlayer.visitanalytics.application.service.processor;

import com.commercefoundry.domainlayer.visitanalytics.application.command.RecordPageViewCommand;
import com.commercefoundry.domainlayer.visitanalytics.application.exception.VisitAnalyticsErrorCode;
import com.commercefoundry.domainlayer.visitanalytics.application.exception.VisitAnalyticsException;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Countries;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Country;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Day;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.PageSummary;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Product;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Referrer;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Summary;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.UtmInfo;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitCountry;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.VisitAnalyticsStore;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitPageDwellQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitPageViewsQueryResult;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
@RequiredArgsConstructor
@Slf4j
public class VisitAnalyticsProcessor {

    private static final ZoneId STORE_ZONE = ZoneId.of("Asia/Seoul");
    private static final int RECEIPT_RETENTION_DAYS = 7;
    private static final int AGGREGATE_RETENTION_DAYS = 400;
    private static final int MAX_REPORT_DAYS = 31;
    /** 체류 한 건의 상한(초) — 탭을 켜 둔 채 자리를 비운 보고가 평균을 끌어올리지 않게 자른다. */
    static final int MAX_DWELL_SECONDS = 1800;

    private final VisitAnalyticsStore store;
    private final Clock clock;

    public void recordProductView(UUID eventId, long productId) {
        store.recordProductView(eventId, productId, today());
    }

    /**
     * referrer · UTM · 국가는 탭 세션의 첫 조회({@code landing})에서만 센다 — 아니면 버린다. 값은 진입 계층이 검증 · 소문자화했고 빠진 값은 null 이다.
     * 국가는 진입 계층이 무엇을 넘기든 허용 목록을 다시 적용해 목록 밖 코드를 미확인으로 센다. null 이면 국가 수집 OFF 다.
     */
    public void recordPageView(RecordPageViewCommand command) {
        boolean landing = command.landing();
        VisitCountry country = landing && command.country() != null ? VisitCountry.of(command.country().code()) : null;
        store.recordPageView(command.eventId(), today(), command.page(), landing,
            landing ? command.referrerHost() : null, landing ? command.utm() : null, country);
    }

    /** {@code seconds} 는 진입 계층이 1 이상으로 검증했다. 상한을 넘으면 잘라 센다. */
    public void recordDwell(UUID eventId, VisitPage page, long seconds) {
        store.recordDwell(eventId, today(), page, (int) Math.min(seconds, MAX_DWELL_SECONDS));
    }

    public List<Product> topProducts(LocalDate from, LocalDate to) {
        validatePeriod(from, to);
        return store.topProducts(from, to).stream().map(row -> new Product(row.productId(), row.views())).toList();
    }

    public List<Day> dailyProduct(long productId, LocalDate from, LocalDate to) {
        validatePeriod(from, to);
        return store.dailyProduct(productId, from, to).stream().map(row -> new Day(row.day(), row.views())).toList();
    }

    /** 페이지 조회 · 유입 · 평균 체류 요약. 페이지별 줄은 조회가 있는 종류만, 조회 수 내림차순 · 코드 오름차순이다. */
    public Summary summary(LocalDate from, LocalDate to) {
        validatePeriod(from, to);
        List<VisitPageViewsQueryResult> views = store.pageViews(from, to);
        Map<VisitPage, VisitPageDwellQueryResult> dwell = store.pageDwell(from, to).stream().collect(Collectors.toMap(VisitPageDwellQueryResult::page, Function.identity()));
        List<PageSummary> pages = views.stream()
            .filter(row -> row.views() > 0)
            .map(row -> {
                VisitPageDwellQueryResult pageDwell = dwell.get(row.page());
                return new PageSummary(row.page(), row.views(), row.landings(),
                    pageDwell == null ? null : average(pageDwell.seconds(), pageDwell.samples()));
            })
            .sorted(Comparator.comparingLong(PageSummary::views).reversed().thenComparing(summary -> summary.page().name()))
            .toList();
        long seconds = dwell.values().stream().mapToLong(VisitPageDwellQueryResult::seconds).sum();
        long samples = dwell.values().stream().mapToLong(VisitPageDwellQueryResult::samples).sum();
        return new Summary(views.stream().mapToLong(VisitPageViewsQueryResult::views).sum(), views.stream().mapToLong(VisitPageViewsQueryResult::landings).sum(),
            average(seconds, samples), pages);
    }

    public List<Referrer> topReferrers(LocalDate from, LocalDate to) {
        validatePeriod(from, to);
        return store.topReferrers(from, to).stream().map(row -> new Referrer(row.host(), row.visits())).toList();
    }

    public Countries countries(LocalDate from, LocalDate to) {
        validatePeriod(from, to);
        try {
            List<Country> rows = new ArrayList<>();
            long totalVisits = 0;
            for (var row : store.countryVisits(from, to)) {
                if (row.countryCode() != null && !VisitCountry.isSupported(row.countryCode())) {
                    log.warn("VISIT_ANALYTICS_004 country aggregate contains an unsupported code");
                    throw new VisitAnalyticsException(VisitAnalyticsErrorCode.COUNTRY_READ_UNAVAILABLE);
                }
                totalVisits = Math.addExact(totalVisits, row.visits());
                rows.add(new Country(row.countryCode(), row.visits()));
            }
            return new Countries(totalVisits, List.copyOf(rows));
        } catch (DataAccessException | TransactionException | ArithmeticException exception) {
            log.warn("VISIT_ANALYTICS_004 country aggregate read failed. causeType={}", exception.getClass().getSimpleName());
            throw new VisitAnalyticsException(VisitAnalyticsErrorCode.COUNTRY_READ_UNAVAILABLE);
        }
    }

    public List<UtmInfo> topUtm(LocalDate from, LocalDate to) {
        validatePeriod(from, to);
        return store.topUtm(from, to).stream().map(row -> new UtmInfo(row.source(), row.medium(), row.campaign(), row.visits())).toList();
    }

    public void purgeExpiredData() {
        LocalDate today = today();
        store.purgeBefore(today.minusDays(RECEIPT_RETENTION_DAYS - 1), today.minusDays(AGGREGATE_RETENTION_DAYS - 1));
    }

    public void purgeExpiredCountryAggregates() {
        store.purgeCountryBefore(today().minusDays(AGGREGATE_RETENTION_DAYS - 1));
    }

    /** 반올림한 초 단위 평균, 표본이 없으면 null. */
    private static Long average(long seconds, long samples) {
        return samples == 0 ? null : Math.round((double) seconds / samples);
    }

    private void validatePeriod(LocalDate from, LocalDate to) {
        LocalDate today = today();
        if (from == null || to == null || from.isBefore(today.minusDays(AGGREGATE_RETENTION_DAYS - 1))
            || to.isAfter(today) || to.isBefore(from) || to.isAfter(from.plusDays(MAX_REPORT_DAYS - 1))) {
            throw new VisitAnalyticsException(VisitAnalyticsErrorCode.INVALID_PERIOD);
        }
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(STORE_ZONE));
    }
}
