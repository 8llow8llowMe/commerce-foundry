package com.commercefoundry.domainlayer.visitanalytics.application.service;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Day;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Product;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Referrer;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Summary;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Utm;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.presenter.VisitAnalyticsPresenter;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.port.in.VisitAnalyticsUseCase;
import com.commercefoundry.domainlayer.visitanalytics.application.service.processor.VisitAnalyticsProcessor;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class VisitAnalyticsFacade implements VisitAnalyticsUseCase {

    private final VisitAnalyticsProcessor processor;

    @Override
    public void recordProductView(UUID eventId, long productId) {
        processor.recordProductView(eventId, productId);
    }

    @Override
    public void recordPageView(UUID eventId, VisitPage page, boolean landing, String referrerHost, String utmSource, String utmMedium,
        String utmCampaign) {
        processor.recordPageView(eventId, page, landing, referrerHost, utmSource, utmMedium, utmCampaign);
    }

    @Override
    public void recordDwell(UUID eventId, VisitPage page, long seconds) {
        processor.recordDwell(eventId, page, seconds);
    }

    @Override
    public List<Product> topProducts(LocalDate from, LocalDate to) {
        return processor.topProducts(from, to).stream().map(row -> VisitAnalyticsPresenter.product(row.productId(), row.views())).toList();
    }

    @Override
    public List<Day> dailyProduct(long productId, LocalDate from, LocalDate to) {
        return processor.dailyProduct(productId, from, to).stream().map(row -> VisitAnalyticsPresenter.day(row.day(), row.views())).toList();
    }

    @Override
    public Summary summary(LocalDate from, LocalDate to) {
        return VisitAnalyticsPresenter.summary(processor.summary(from, to));
    }

    @Override
    public List<Referrer> topReferrers(LocalDate from, LocalDate to) {
        return processor.topReferrers(from, to).stream().map(VisitAnalyticsPresenter::referrer).toList();
    }

    @Override
    public List<Utm> topUtm(LocalDate from, LocalDate to) {
        return processor.topUtm(from, to).stream().map(VisitAnalyticsPresenter::utm).toList();
    }

    @Override
    public void purgeExpiredData() {
        processor.purgeExpiredData();
    }
}
