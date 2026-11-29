package com.commercefoundry.domainlayer.visitanalytics.application.port.in;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Day;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Product;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Referrer;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Summary;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Utm;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public interface VisitAnalyticsUseCase {

    void recordProductView(UUID eventId, long productId);

    /** 검증된 페이지 조회 — referrer · UTM 은 landing 일 때만 센다. 빠진 값은 null. */
    void recordPageView(UUID eventId, VisitPage page, boolean landing, String referrerHost, String utmSource, String utmMedium, String utmCampaign);

    /** 검증된 체류 시간(1초 이상) — 상한을 넘으면 잘라 센다. */
    void recordDwell(UUID eventId, VisitPage page, long seconds);

    List<Product> topProducts(LocalDate from, LocalDate to);

    List<Day> dailyProduct(long productId, LocalDate from, LocalDate to);

    Summary summary(LocalDate from, LocalDate to);

    List<Referrer> topReferrers(LocalDate from, LocalDate to);

    List<Utm> topUtm(LocalDate from, LocalDate to);

    void purgeExpiredData();
}
