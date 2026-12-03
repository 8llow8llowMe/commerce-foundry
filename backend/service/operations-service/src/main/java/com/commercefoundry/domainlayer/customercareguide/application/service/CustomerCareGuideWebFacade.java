package com.commercefoundry.domainlayer.customercareguide.application.service;

import com.commercefoundry.domainlayer.customercareguide.adapter.in.web.dto.response.CustomerCareGuideWebResponse;
import com.commercefoundry.domainlayer.customercareguide.adapter.in.web.presenter.CustomerCareGuideWebPresenter;
import com.commercefoundry.domainlayer.customercareguide.application.port.in.CustomerCareGuideWebUseCase;
import com.commercefoundry.domainlayer.customercareguide.application.service.processor.CustomerCareGuideProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CustomerCareGuideWebFacade implements CustomerCareGuideWebUseCase {

    private final CustomerCareGuideProcessor processor;
    private final CustomerCareGuideWebPresenter presenter;

    @Override
    public CustomerCareGuideWebResponse published(String locale) {
        return presenter.published(processor.published(locale));
    }
}
