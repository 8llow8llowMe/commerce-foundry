package com.commercefoundry.domainlayer.pagedocument.application.port.in;

import com.commercefoundry.domainlayer.pagedocument.application.info.PageDocumentDraftInfo;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersionSummary;
import java.util.Optional;
import org.springframework.data.domain.Page;

/** 페이지 초안 저장과 버전 조회의 서비스 내부 진입점. */
public interface PageDocumentUseCase {
    PageVersion create(String slug, String title, String documentJson, long authoredBy);

    PageVersion append(String slug, int expectedVersion, String title, String documentJson, long authoredBy);

    PageDocumentDraftInfo append(long pageId, int expectedVersion, String title, String documentJson, long authoredBy);

    PageDocumentDraftInfo latest(long pageId);

    Page<PageVersionSummary> versionHistory(long pageId, int page, int size);

    PageDocumentDraftInfo version(long pageId, int version);

    PagePublication publish(long pageId, int expectedVersion, long actorMemberId);

    Page<PagePublication> publicationHistory(long pageId, int page, int size);

    PageDocumentDraftInfo restorePublication(long pageId, int sourceVersion, int expectedVersion, long actorMemberId);

    Optional<PageVersion> findVersion(String slug, int version);
}
