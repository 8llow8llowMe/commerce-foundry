package com.commercefoundry.domainlayer.visitanalytics.application.info;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import java.time.LocalDate;
import java.util.List;

public final class VisitAnalyticsInfos {

    private VisitAnalyticsInfos() {
    }

    public record Product(long productId, long views) {
    }

    public record Day(LocalDate day, long views) {
    }

    /** 기간 요약 — 방문은 유입 수(탭 세션의 첫 페이지 조회)이고 고유 방문자가 아니다. 체류 보고가 없으면 평균은 null. */
    public record Summary(long pageViews, long visits, Long averageDwellSeconds, List<PageSummary> pages) {
    }

    public record PageSummary(VisitPage page, long views, long visits, Long averageDwellSeconds) {
    }

    public record Countries(long totalVisits, List<Country> rows) {
    }

    public record Country(String countryCode, long visits) {
    }

    /** 직접 유입은 host null. */
    public record Referrer(String host, long visits) {
    }

    public record UtmInfo(String source, String medium, String campaign, long visits) {
    }
}
