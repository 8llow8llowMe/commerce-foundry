package com.commercefoundry.domainlayer.pagedocument.application.port.in;

import com.commercefoundry.domainlayer.pagedocument.application.info.PageDocumentDraftInfo;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import java.util.Optional;

/** 페이지 초안 저장과 버전 조회의 서비스 내부 진입점. */
public interface PageDocumentUseCase {
    PageVersion create(String slug, String title, String documentJson, long authoredBy);

    PageVersion append(String slug, int expectedVersion, String title, String documentJson, long authoredBy);

    PageDocumentDraftInfo append(long pageId, int expectedVersion, String title, String documentJson, long authoredBy);

    PageDocumentDraftInfo latest(long pageId);

    Optional<PageVersion> findVersion(String slug, int version);
}
