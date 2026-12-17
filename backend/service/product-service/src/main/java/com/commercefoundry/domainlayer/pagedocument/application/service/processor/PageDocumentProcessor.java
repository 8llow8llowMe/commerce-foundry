package com.commercefoundry.domainlayer.pagedocument.application.service.processor;

import com.commercefoundry.domainlayer.pagedocument.application.info.PageDocumentDraftInfo;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageDocumentRepositoryPort;
import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDraft;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersionSummary;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class PageDocumentProcessor {
    private final PageDocumentRepositoryPort repository;
    private final SnowflakeIdGenerator idGenerator;
    private final Clock clock;

    @Transactional(propagation = Propagation.MANDATORY)
    public PageVersion create(PageSlug slug, PageDraft draft, long authoredBy) {
        Page page = Page.create(idGenerator.generateId(), slug);
        repository.insert(page);
        return insertVersion(page, draft, authoredBy);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Page lockForWrite(long pageId) {
        return repository.findByIdForUpdate(pageId)
            .orElseThrow(() -> new PageDocumentException(PageDocumentException.Reason.NOT_FOUND));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Page lockForWrite(PageSlug slug) {
        return repository.findBySlugForUpdate(slug)
            .orElseThrow(() -> new PageDocumentException(PageDocumentException.Reason.NOT_FOUND));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PageDocumentDraftInfo appendToLockedPage(Page page, int expectedVersion, PageDraft draft, long authoredBy) {
        return new PageDocumentDraftInfo(page.slug().value(), append(page, expectedVersion, draft, authoredBy));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PagePublication recordPublication(PageVersion version, long publishedBy) {
        var publication = new PagePublication(version.pageId(), version.version(), publishedBy,
            clock.instant().truncatedTo(ChronoUnit.MICROS));
        repository.insertPublication(publication);
        return publication;
    }

    public Optional<PagePublication> findPublication(long pageId, int version) {
        return repository.findPublication(pageId, version);
    }

    public org.springframework.data.domain.Page<PagePublication> publicationHistory(long pageId, int index, int size) {
        requirePage(pageId);
        var pageable = PageRequest.of(index, size);
        // 새 게시가 더 큰 버전을 추가해도 이 요청의 목록과 전체 건수 범위는 고정한다.
        return repository.findLatestPublication(pageId)
            .map(latest -> repository.findPublications(pageId, latest.version(), pageable))
            .orElseGet(() -> org.springframework.data.domain.Page.empty(pageable));
    }

    public PageDocumentDraftInfo latest(long pageId) {
        Page page = requirePage(pageId);
        var version = repository.findVersion(page.id(), page.latestVersion())
            .orElseThrow(() -> new IllegalStateException("최신 페이지 문서 버전이 없습니다."));
        return new PageDocumentDraftInfo(page.slug().value(), version);
    }

    public org.springframework.data.domain.Page<PageVersionSummary> versionHistory(long pageId, int index, int size) {
        Page page = requirePage(pageId);
        var pageable = PageRequest.of(index, size);
        // 발급과 저장이 한 트랜잭션이므로 루트의 최신 번호로 건수와 읽을 범위를 함께 고정한다.
        long lastVersion = page.latestVersion() - pageable.getOffset();
        if (lastVersion < 1) {
            return new PageImpl<>(List.of(), pageable, page.latestVersion());
        }
        int firstVersion = (int) Math.max(1, lastVersion - size + 1);
        var summaries = repository.findVersionSummaries(page.id(), firstVersion, (int) lastVersion);
        return new PageImpl<>(summaries, pageable, page.latestVersion());
    }

    public PageDocumentDraftInfo version(long pageId, int versionNumber) {
        Page page = requirePage(pageId);
        return new PageDocumentDraftInfo(page.slug().value(), requireVersion(page.id(), versionNumber));
    }

    public PageVersion requireVersion(long pageId, int versionNumber) {
        return repository.findVersion(pageId, versionNumber)
            .orElseThrow(() -> new PageDocumentException(PageDocumentException.Reason.NOT_FOUND));
    }

    private Page requirePage(long pageId) {
        return repository.findById(pageId)
            .orElseThrow(() -> new PageDocumentException(PageDocumentException.Reason.NOT_FOUND));
    }

    private PageVersion append(Page page, int expectedVersion, PageDraft draft, long authoredBy) {
        Page next = page.append(expectedVersion);
        repository.updateLatestVersion(next);
        return insertVersion(next, draft, authoredBy);
    }

    public Optional<PageVersion> findVersion(PageSlug slug, int version) {
        return repository.findVersion(slug, version);
    }

    /** 버전을 만드는 단일 깔때기(생성 · 편집 · 복원). 이미지 참조도 여기서 함께 기록해 익명 조회가 현재 게시본의 참조만 판정하게 한다 (#75). */
    private PageVersion insertVersion(Page page, PageDraft draft, long authoredBy) {
        var version = new PageVersion(page.id(), page.latestVersion(), draft.title(), draft.schemaVersion(),
            draft.documentJson(), authoredBy, clock.instant().truncatedTo(ChronoUnit.MICROS));
        repository.insertVersion(version, draft.assetIds());
        return version;
    }

    public Optional<String> findPublishedDocumentJson(PageSlug slug) {
        return repository.findPublishedDocumentJson(slug);
    }

    /** 이미지 블록은 같은 페이지가 소유한 이미지 자산만 가리킨다. 이미지가 없는 초안은 자산 원장을 조회하지 않는다. */
    public void requireOwnedImages(long pageId, PageDraft draft) {
        Set<UUID> assetIds = draft.assetIds();
        if (!assetIds.isEmpty() && !repository.findImageAssetIds(pageId, assetIds).containsAll(assetIds)) {
            throw new PageDocumentException(PageDocumentException.Reason.ASSET_REFERENCE);
        }
    }
}
