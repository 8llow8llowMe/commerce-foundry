package com.commercefoundry.domainlayer.pagedocument.application.info;

import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;

public record PageDocumentDraftInfo(String slug, PageVersion version) {
}
