package com.commercefoundry.domainlayer.visitanalytics.application.port.out;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitCountry;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitUtm;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitCountryVisitsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitDailyViewsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitPageDwellQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitPageViewsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitProductViewsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitReferrerVisitsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitUtmVisitsQueryResult;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public interface VisitAnalyticsStore {

    List<VisitCountryVisitsQueryResult> countryVisits(LocalDate from, LocalDate to);

    void recordProductView(UUID eventId, long productId, LocalDate day);

    /**
     * 페이지 조회 한 건 (#226) — 영수증으로 중복을 거른 뒤 페이지 종류별 조회 수를, {@code landing} 이면 유입 수 · 출처 호스트 · UTM 조합 · 국가를 같은 트랜잭션에서 올린다.
     *
     * @param referrerHost 검증된 외부 출처 호스트, 직접 유입은 null (landing 일 때만 센다)
     * @param utm 검증된 UTM 조합, 없으면 null (landing 일 때만 센다)
     * @param country 국가 또는 미확인({@link VisitCountry#unknown()}). null 이면 국가 집계를 건드리지 않는다 — 국가 테이블이 없는 운영에서도 안전하다
     *     (landing 일 때만 센다)
     */
    void recordPageView(UUID eventId, LocalDate day, VisitPage page, boolean landing, String referrerHost, VisitUtm utm, VisitCountry country);

    /** 체류 시간 한 건 (#226) — 영수증으로 중복을 거른 뒤 페이지 종류별 합계 · 건수를 같은 트랜잭션에서 올린다. */
    void recordDwell(UUID eventId, LocalDate day, VisitPage page, int seconds);

    List<VisitProductViewsQueryResult> topProducts(LocalDate from, LocalDate to);

    List<VisitDailyViewsQueryResult> dailyProduct(long productId, LocalDate from, LocalDate to);

    /** 기간 안 페이지 종류별 조회 · 유입 합계 (조회가 있는 종류만). */
    List<VisitPageViewsQueryResult> pageViews(LocalDate from, LocalDate to);

    /** 기간 안 페이지 종류별 체류 합계 · 건수 (보고가 있는 종류만). */
    List<VisitPageDwellQueryResult> pageDwell(LocalDate from, LocalDate to);

    /** 기간 안 출처 호스트별 유입 상위 20개 — 유입 내림차순 · 호스트 오름차순, 직접 유입은 host null. */
    List<VisitReferrerVisitsQueryResult> topReferrers(LocalDate from, LocalDate to);

    /** 기간 안 UTM 조합별 유입 상위 20개 — 유입 내림차순 · source · medium · campaign 오름차순, 빠진 값은 null. */
    List<VisitUtmVisitsQueryResult> topUtm(LocalDate from, LocalDate to);

    void purgeBefore(LocalDate receiptCutoff, LocalDate aggregateCutoff);

    /** 국가별 일간 집계만 컷오프 전날까지 지운다 — {@link #purgeBefore} 와 별도 트랜잭션이다. */
    void purgeCountryBefore(LocalDate aggregateCutoff);
}
