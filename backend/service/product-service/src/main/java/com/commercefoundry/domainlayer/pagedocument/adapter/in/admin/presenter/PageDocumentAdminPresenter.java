package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageDocumentAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.application.info.PageDocumentDraftInfo;
import org.springframework.stereotype.Component;

@Component
public class PageDocumentAdminPresenter {
    public PageDocumentAdminResponse toResponse(PageDocumentDraftInfo draft) {
        var version = draft.version();
        return new PageDocumentAdminResponse(Long.toString(version.pageId()), draft.slug(), version.version(), version.title(),
            version.schemaVersion(), version.documentJson(), Long.toString(version.authoredBy()), version.createdAt());
    }
}
