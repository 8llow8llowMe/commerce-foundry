package com.commercefoundry.domainlayer.storetheme.application.service;

import com.commercefoundry.domainlayer.storetheme.adapter.in.web.dto.response.StoreThemeWebResponse;
import com.commercefoundry.domainlayer.storetheme.adapter.in.web.presenter.StoreThemeWebPresenter;
import com.commercefoundry.domainlayer.storetheme.application.port.in.StoreThemeWebUseCase;
import com.commercefoundry.domainlayer.storetheme.application.service.processor.StoreThemeProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class StoreThemeWebFacade implements StoreThemeWebUseCase {
    private final StoreThemeProcessor processor;
    private final StoreThemeWebPresenter presenter;

    @Override
    public StoreThemeWebResponse.Published published() {
        return presenter.published(processor.published());
    }
}
