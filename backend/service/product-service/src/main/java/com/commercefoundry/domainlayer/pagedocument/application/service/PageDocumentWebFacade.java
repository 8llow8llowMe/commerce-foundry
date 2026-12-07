package com.commercefoundry.domainlayer.pagedocument.application.service;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response.PageDocumentWebResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.presenter.PageDocumentWebPresenter;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentErrorCode;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentWebException;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentWebUseCase;
import com.commercefoundry.domainlayer.pagedocument.application.service.processor.PageDocumentProcessor;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PageDocumentWebFacade implements PageDocumentWebUseCase {
    private final PageDocumentProcessor pages;
    private final PageDocumentWebPresenter presenter;

    @Override
    public PageDocumentWebResponse getPublishedDocument(String slug) {
        PageSlug pageSlug;
        try {
            pageSlug = new PageSlug(slug);
        } catch (PageDocumentException exception) {
            throw new PageDocumentWebException(PageDocumentErrorCode.SLUG);
        }
        String documentJson = pages.findPublishedDocumentJson(pageSlug)
            .orElseThrow(() -> new PageDocumentWebException(PageDocumentErrorCode.NOT_FOUND));
        return presenter.toResponse(documentJson);
    }
}
