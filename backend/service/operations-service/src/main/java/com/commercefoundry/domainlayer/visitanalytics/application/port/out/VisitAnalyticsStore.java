package com.commercefoundry.domainlayer.visitanalytics.application.port.out;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public interface VisitAnalyticsStore {

    void recordProductView(UUID eventId, long productId, LocalDate day);

    /**
     * 페이지 조회 한 건 (#226) — 영수증으로 중복을 거른 뒤 페이지 종류별 조회 수를, {@code landing} 이면 유입 수 · 출처 호스트 · UTM 조합을 같은 트랜잭션에서 올린다.
     *
     * @param referrerHost 검증된 외부 출처 호스트, 직접 유입은 null (landing 일 때만 센다)
     * @param utm 검증된 UTM 조합, 없으면 null (landing 일 때만 센다)
     */
    void recordPageView(UUID eventId, LocalDate day, VisitPage page, boolean landing, String referrerHost, Utm utm);

    /** 체류 시간 한 건 (#226) — 영수증으로 중복을 거른 뒤 페이지 종류별 합계 · 건수를 같은 트랜잭션에서 올린다. */
    void recordDwell(UUID eventId, LocalDate day, VisitPage page, int seconds);

    List<ProductViews> topProducts(LocalDate from, LocalDate to);

    List<DailyViews> dailyProduct(long productId, LocalDate from, LocalDate to);

    /** 기간 안 페이지 종류별 조회 · 유입 합계 (조회가 있는 종류만). */
    List<PageViews> pageViews(LocalDate from, LocalDate to);

    /** 기간 안 페이지 종류별 체류 합계 · 건수 (보고가 있는 종류만). */
    List<PageDwell> pageDwell(LocalDate from, LocalDate to);

    /** 기간 안 출처 호스트별 유입 상위 20개 — 유입 내림차순 · 호스트 오름차순, 직접 유입은 host null. */
    List<ReferrerVisits> topReferrers(LocalDate from, LocalDate to);

    /** 기간 안 UTM 조합별 유입 상위 20개 — 유입 내림차순 · source · medium · campaign 오름차순, 빠진 값은 null. */
    List<UtmVisits> topUtm(LocalDate from, LocalDate to);

    void purgeBefore(LocalDate receiptCutoff, LocalDate aggregateCutoff);

    /** 검증된 UTM 값 — 빠진 값은 null, 셋 다 null 이면 쓰지 않는다. */
    record Utm(String source, String medium, String campaign) {
    }

    record ProductViews(long productId, long views) {
    }

    record DailyViews(LocalDate day, long views) {
    }

    record PageViews(VisitPage page, long views, long landings) {
    }

    record PageDwell(VisitPage page, long seconds, long samples) {
    }

    record ReferrerVisits(String host, long visits) {
    }

    record UtmVisits(String source, String medium, String campaign, long visits) {
    }
}
