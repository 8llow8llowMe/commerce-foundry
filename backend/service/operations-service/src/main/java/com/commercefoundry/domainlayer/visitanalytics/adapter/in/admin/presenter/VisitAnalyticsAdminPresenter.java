package com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Countries;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Country;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Day;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.PageSummary;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Product;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Referrer;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Summary;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Utm;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos;
import org.springframework.stereotype.Component;

@Component
public class VisitAnalyticsAdminPresenter {

    public Product product(VisitAnalyticsInfos.Product info) {
        return new Product(Long.toString(info.productId()), info.views());
    }

    public Day day(VisitAnalyticsInfos.Day info) {
        return new Day(info.day(), info.views());
    }

    public Summary summary(VisitAnalyticsInfos.Summary info) {
        return new Summary(info.pageViews(), info.visits(), info.averageDwellSeconds(), info.pages().stream()
            .map(page -> new PageSummary(page.page().toMetadata(), page.views(), page.visits(), page.averageDwellSeconds())).toList());
    }

    public Referrer referrer(VisitAnalyticsInfos.Referrer info) {
        return new Referrer(info.host(), info.visits());
    }

    public Countries countries(VisitAnalyticsInfos.Countries info) {
        return new Countries(info.totalVisits(), info.rows().stream()
            .map(row -> new Country(row.countryCode(), row.visits())).toList());
    }

    public Utm utm(VisitAnalyticsInfos.UtmInfo info) {
        return new Utm(info.source(), info.medium(), info.campaign(), info.visits());
    }
}
