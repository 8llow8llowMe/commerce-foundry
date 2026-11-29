package com.commercefoundry.domainlayer.visitanalytics.application.service.processor;

import com.commercefoundry.domainlayer.visitanalytics.application.exception.VisitAnalyticsErrorCode;
import com.commercefoundry.domainlayer.visitanalytics.application.exception.VisitAnalyticsException;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Day;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.PageSummary;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Product;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Referrer;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Summary;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Utm;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.VisitAnalyticsStore;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.VisitAnalyticsStore.PageDwell;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.VisitAnalyticsStore.PageViews;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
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

    /** referrer · UTM 은 탭 세션의 첫 조회({@code landing})에서만 센다 — 아니면 버린다. 값은 진입 계층이 검증 · 소문자화했고 빠진 값은 null 이다. */
    public void recordPageView(UUID eventId, VisitPage page, boolean landing, String referrerHost, String utmSource, String utmMedium,
        String utmCampaign) {
        if (!landing) {
            store.recordPageView(eventId, today(), page, false, null, null);
            return;
        }
        boolean hasUtm = utmSource != null || utmMedium != null || utmCampaign != null;
        store.recordPageView(eventId, today(), page, true, referrerHost,
            hasUtm ? new VisitAnalyticsStore.Utm(utmSource, utmMedium, utmCampaign) : null);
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
        List<PageViews> views = store.pageViews(from, to);
        Map<VisitPage, PageDwell> dwell = store.pageDwell(from, to).stream().collect(Collectors.toMap(PageDwell::page, Function.identity()));
        List<PageSummary> pages = views.stream()
            .filter(row -> row.views() > 0)
            .map(row -> {
                PageDwell pageDwell = dwell.get(row.page());
                return new PageSummary(row.page(), row.views(), row.landings(),
                    pageDwell == null ? null : average(pageDwell.seconds(), pageDwell.samples()));
            })
            .sorted(Comparator.comparingLong(PageSummary::views).reversed().thenComparing(summary -> summary.page().name()))
            .toList();
        long seconds = dwell.values().stream().mapToLong(PageDwell::seconds).sum();
        long samples = dwell.values().stream().mapToLong(PageDwell::samples).sum();
        return new Summary(views.stream().mapToLong(PageViews::views).sum(), views.stream().mapToLong(PageViews::landings).sum(),
            average(seconds, samples), pages);
    }

    public List<Referrer> topReferrers(LocalDate from, LocalDate to) {
        validatePeriod(from, to);
        return store.topReferrers(from, to).stream().map(row -> new Referrer(row.host(), row.visits())).toList();
    }

    public List<Utm> topUtm(LocalDate from, LocalDate to) {
        validatePeriod(from, to);
        return store.topUtm(from, to).stream().map(row -> new Utm(row.source(), row.medium(), row.campaign(), row.visits())).toList();
    }

    public void purgeExpiredData() {
        LocalDate today = today();
        store.purgeBefore(today.minusDays(RECEIPT_RETENTION_DAYS - 1), today.minusDays(AGGREGATE_RETENTION_DAYS - 1));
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
