package com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Day;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.PageSummary;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Product;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Referrer;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Summary;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Utm;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos;
import java.time.LocalDate;

public final class VisitAnalyticsPresenter {

    private VisitAnalyticsPresenter() {
    }

    public static Product product(long productId, long views) {
        return new Product(Long.toString(productId), views);
    }

    public static Day day(LocalDate day, long views) {
        return new Day(day, views);
    }

    public static Summary summary(VisitAnalyticsInfos.Summary info) {
        return new Summary(info.pageViews(), info.visits(), info.averageDwellSeconds(), info.pages().stream()
            .map(page -> new PageSummary(page.page().toMetadata(), page.views(), page.visits(), page.averageDwellSeconds())).toList());
    }

    public static Referrer referrer(VisitAnalyticsInfos.Referrer info) {
        return new Referrer(info.host(), info.visits());
    }

    public static Utm utm(VisitAnalyticsInfos.Utm info) {
        return new Utm(info.source(), info.medium(), info.campaign(), info.visits());
    }
}
