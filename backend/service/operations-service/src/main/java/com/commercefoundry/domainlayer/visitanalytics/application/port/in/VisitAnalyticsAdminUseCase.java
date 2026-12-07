package com.commercefoundry.domainlayer.visitanalytics.application.port.in;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Countries;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Day;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Product;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Referrer;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Summary;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Utm;
import java.time.LocalDate;
import java.util.List;

public interface VisitAnalyticsAdminUseCase {

    List<Product> topProducts(LocalDate from, LocalDate to);

    List<Day> dailyProduct(long productId, LocalDate from, LocalDate to);

    Summary summary(LocalDate from, LocalDate to);

    Countries countries(LocalDate from, LocalDate to);

    List<Referrer> topReferrers(LocalDate from, LocalDate to);

    List<Utm> topUtm(LocalDate from, LocalDate to);
}
