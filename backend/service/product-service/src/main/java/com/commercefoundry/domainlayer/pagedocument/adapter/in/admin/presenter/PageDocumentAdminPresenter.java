package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageDocumentAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PagePublicationAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageVersionAdminSummary;
import com.commercefoundry.domainlayer.pagedocument.application.info.PageDocumentDraftInfo;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersionSummary;
import com.commercefoundry.persistence.dto.PageResponse;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

@Component
public class PageDocumentAdminPresenter {
    public PageResponse<PageVersionAdminSummary> toHistory(Page<PageVersionSummary> versions) {
        return PageResponse.of(versions).map(version -> new PageVersionAdminSummary(Long.toString(version.pageId()),
            version.versionNumber(), version.title(), version.schemaVersion(), Long.toString(version.authoredBy()), version.createdAt()));
    }

    public PageResponse<PagePublicationAdminResponse> toPublicationHistory(Page<PagePublication> publications) {
        return PageResponse.of(publications).map(this::toPublicationResponse);
    }

    public PagePublicationAdminResponse toPublicationResponse(PagePublication publication) {
        return new PagePublicationAdminResponse(Long.toString(publication.pageId()), publication.version(),
            Long.toString(publication.publishedBy()), publication.publishedAt());
    }

    public PageDocumentAdminResponse toResponse(PageDocumentDraftInfo draft) {
        var version = draft.version();
        return new PageDocumentAdminResponse(Long.toString(version.pageId()), draft.slug(), version.version(), version.title(),
            version.schemaVersion(), version.documentJson(), Long.toString(version.authoredBy()), version.createdAt());
    }
}
