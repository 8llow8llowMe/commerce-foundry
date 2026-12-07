package com.commercefoundry.domainlayer.visitanalytics.application.service;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Countries;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Day;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Product;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Referrer;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Summary;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Utm;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.presenter.VisitAnalyticsAdminPresenter;
import com.commercefoundry.domainlayer.visitanalytics.application.port.in.VisitAnalyticsAdminUseCase;
import com.commercefoundry.domainlayer.visitanalytics.application.service.processor.VisitAnalyticsProcessor;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class VisitAnalyticsAdminFacade implements VisitAnalyticsAdminUseCase {

    private final VisitAnalyticsProcessor processor;
    private final VisitAnalyticsAdminPresenter presenter;

    @Override
    public List<Product> topProducts(LocalDate from, LocalDate to) {
        return processor.topProducts(from, to).stream().map(presenter::product).toList();
    }

    @Override
    public List<Day> dailyProduct(long productId, LocalDate from, LocalDate to) {
        return processor.dailyProduct(productId, from, to).stream().map(presenter::day).toList();
    }

    @Override
    public Summary summary(LocalDate from, LocalDate to) {
        return presenter.summary(processor.summary(from, to));
    }

    @Override
    public Countries countries(LocalDate from, LocalDate to) {
        return presenter.countries(processor.countries(from, to));
    }

    @Override
    public List<Referrer> topReferrers(LocalDate from, LocalDate to) {
        return processor.topReferrers(from, to).stream().map(presenter::referrer).toList();
    }

    @Override
    public List<Utm> topUtm(LocalDate from, LocalDate to) {
        return processor.topUtm(from, to).stream().map(presenter::utm).toList();
    }
}
