package com.commercefoundry.domainlayer.pagedocument.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response.PageDocumentWebResponse;
import org.springframework.stereotype.Component;

@Component
public class PageDocumentWebPresenter {
    public PageDocumentWebResponse toResponse(String documentJson) {
        return new PageDocumentWebResponse(documentJson);
    }
}
