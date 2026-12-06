package com.commercefoundry.domainlayer.pagedocument.application.port.in;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageDocumentAdminResponse;

public interface PageDocumentAdminUseCase {
    PageDocumentAdminResponse create(String slug, String title, String documentJson, long actorMemberId);

    PageDocumentAdminResponse latest(long pageId);

    PageDocumentAdminResponse save(long pageId, int expectedVersion, String title, String documentJson, long actorMemberId);
}
