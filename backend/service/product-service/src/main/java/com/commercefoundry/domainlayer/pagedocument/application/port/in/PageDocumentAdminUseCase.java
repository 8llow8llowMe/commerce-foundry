package com.commercefoundry.domainlayer.pagedocument.application.port.in;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageDocumentAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PagePublicationAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageVersionAdminSummary;
import com.commercefoundry.persistence.dto.PageResponse;

public interface PageDocumentAdminUseCase {
    PageDocumentAdminResponse create(String slug, String title, String documentJson, long actorMemberId);

    PageDocumentAdminResponse latest(long pageId);

    PageResponse<PageVersionAdminSummary> versionHistory(long pageId, int page, int size);

    PageDocumentAdminResponse version(long pageId, int version);

    PagePublicationAdminResponse publish(long pageId, int expectedVersion, long actorMemberId);

    PageResponse<PagePublicationAdminResponse> publicationHistory(long pageId, int page, int size);

    PageDocumentAdminResponse restorePublication(long pageId, int sourceVersion, int expectedVersion, long actorMemberId);

    PageDocumentAdminResponse save(long pageId, int expectedVersion, String title, String documentJson, long actorMemberId);
}
