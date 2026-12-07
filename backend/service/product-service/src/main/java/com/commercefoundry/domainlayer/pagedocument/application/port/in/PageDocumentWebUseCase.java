package com.commercefoundry.domainlayer.pagedocument.application.port.in;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response.PageDocumentWebResponse;

public interface PageDocumentWebUseCase {
    PageDocumentWebResponse getPublishedDocument(String slug);
}
