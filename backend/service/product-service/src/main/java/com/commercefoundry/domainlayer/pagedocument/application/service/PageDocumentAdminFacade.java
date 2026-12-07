package com.commercefoundry.domainlayer.pagedocument.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.ProductAdminAuditProcessor;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageDocumentAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PagePublicationAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageVersionAdminSummary;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.presenter.PageDocumentAdminPresenter;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentAdminException;
import com.commercefoundry.domainlayer.pagedocument.application.info.PageDocumentDraftInfo;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentAdminUseCase;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentUseCase;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.persistence.dto.PageResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 초안 유스케이스의 쓰기 트랜잭션이 끝난 뒤 관리자 감사 결과를 남긴다. */
@Service
@RequiredArgsConstructor
public class PageDocumentAdminFacade implements PageDocumentAdminUseCase {
    private final PageDocumentUseCase pages;
    private final PageDocumentAdminPresenter presenter;
    private final ProductAdminAuditProcessor audit;

    @Override
    public PageDocumentAdminResponse create(String slug, String title, String documentJson, long actorMemberId) {
        PageVersion version;
        try {
            version = pages.create(slug, title, documentJson, actorMemberId);
        } catch (RuntimeException exception) {
            audit.pageDocumentCreated(actorMemberId, null, false);
            throw translate(exception);
        }
        audit.pageDocumentCreated(actorMemberId, version.pageId(), true);
        return presenter.toResponse(new PageDocumentDraftInfo(slug, version));
    }

    @Override
    public PageDocumentAdminResponse latest(long pageId) {
        try {
            return presenter.toResponse(pages.latest(pageId));
        } catch (PageDocumentException exception) {
            throw new PageDocumentAdminException(exception);
        }
    }

    @Override
    public PageResponse<PageVersionAdminSummary> versionHistory(long pageId, int page, int size) {
        try {
            return presenter.toHistory(pages.versionHistory(pageId, page, size));
        } catch (PageDocumentException exception) {
            throw new PageDocumentAdminException(exception);
        }
    }

    @Override
    public PageDocumentAdminResponse version(long pageId, int version) {
        try {
            return presenter.toResponse(pages.version(pageId, version));
        } catch (PageDocumentException exception) {
            throw new PageDocumentAdminException(exception);
        }
    }

    @Override
    public PageDocumentAdminResponse save(long pageId, int expectedVersion, String title, String documentJson, long actorMemberId) {
        PageDocumentDraftInfo saved;
        try {
            saved = pages.append(pageId, expectedVersion, title, documentJson, actorMemberId);
        } catch (RuntimeException exception) {
            audit.pageDocumentSaved(actorMemberId, pageId, false);
            throw translate(exception);
        }
        audit.pageDocumentSaved(actorMemberId, pageId, true);
        return presenter.toResponse(saved);
    }

    @Override
    public PagePublicationAdminResponse publish(long pageId, int expectedVersion, long actorMemberId) {
        PagePublication publication;
        try {
            publication = pages.publish(pageId, expectedVersion, actorMemberId);
        } catch (RuntimeException exception) {
            audit.pageDocumentPublished(actorMemberId, pageId, false);
            throw translate(exception);
        }
        audit.pageDocumentPublished(actorMemberId, pageId, true);
        return presenter.toPublicationResponse(publication);
    }

    @Override
    public PageResponse<PagePublicationAdminResponse> publicationHistory(long pageId, int page, int size) {
        try {
            return presenter.toPublicationHistory(pages.publicationHistory(pageId, page, size));
        } catch (PageDocumentException exception) {
            throw new PageDocumentAdminException(exception);
        }
    }

    @Override
    public PageDocumentAdminResponse restorePublication(long pageId, int sourceVersion, int expectedVersion, long actorMemberId) {
        PageDocumentDraftInfo restored;
        try {
            restored = pages.restorePublication(pageId, sourceVersion, expectedVersion, actorMemberId);
        } catch (RuntimeException exception) {
            audit.pageDocumentRestored(actorMemberId, pageId, false);
            throw translate(exception);
        }
        audit.pageDocumentRestored(actorMemberId, pageId, true);
        return presenter.toResponse(restored);
    }

    private static RuntimeException translate(RuntimeException exception) {
        return exception instanceof PageDocumentException domain ? new PageDocumentAdminException(domain) : exception;
    }
}
