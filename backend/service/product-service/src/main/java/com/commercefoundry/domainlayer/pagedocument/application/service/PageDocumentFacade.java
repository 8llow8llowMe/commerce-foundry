package com.commercefoundry.domainlayer.pagedocument.application.service;

import com.commercefoundry.domainlayer.look.application.service.processor.LookProcessor;
import com.commercefoundry.domainlayer.pagedocument.application.info.PageDocumentDraftInfo;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentUseCase;
import com.commercefoundry.domainlayer.pagedocument.application.service.processor.PageDocumentProcessor;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDraft;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersionSummary;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductLookupProcessor;
import com.commercefoundry.global.properties.PageDocumentProperties;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PageDocumentFacade implements PageDocumentUseCase {
    private final PageDocumentProcessor pages;
    private final ProductLookupProcessor products;
    private final LookProcessor looks;
    private final PageDocumentProperties properties;

    @Override
    @Transactional
    public PageVersion create(String slug, String title, String documentJson, long authoredBy) {
        PageSlug pageSlug = new PageSlug(slug);
        PageDraft draft = validateDraft(title, documentJson, authoredBy);
        // 페이지 이미지는 이미 있는 페이지에 올린다. 만들기 전의 페이지가 소유한 자산은 없다
        if (!draft.assetIds().isEmpty()) {
            throw new PageDocumentException(PageDocumentException.Reason.ASSET_REFERENCE);
        }
        return pages.create(pageSlug, draft, authoredBy);
    }

    @Override
    @Transactional(timeout = 5)
    public PageVersion append(String slug, int expectedVersion, String title, String documentJson, long authoredBy) {
        PageSlug pageSlug = new PageSlug(slug);
        PageDraft draft = validateDraft(title, documentJson, authoredBy);
        var page = pages.lockForWrite(pageSlug);
        // slug 로는 잠그기 전에 페이지 아이디를 모른다. 자산 행은 불변이라 잠근 뒤 확인해도 아이디 경로와 판정이 같다
        requirePageImages(page.id(), draft);
        return pages.appendToLockedPage(page, expectedVersion, draft, authoredBy).version();
    }

    @Override
    @Transactional(timeout = 5)
    public PageDocumentDraftInfo append(long pageId, int expectedVersion, String title, String documentJson, long authoredBy) {
        PageDraft draft = validateDraft(title, documentJson, authoredBy);
        requirePageImages(pageId, draft);
        return pages.append(pageId, expectedVersion, draft, authoredBy);
    }

    @Override
    @Transactional(readOnly = true)
    public PageDocumentDraftInfo latest(long pageId) {
        return pages.latest(pageId);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PageVersionSummary> versionHistory(long pageId, int page, int size) {
        return pages.versionHistory(pageId, page, size);
    }

    @Override
    @Transactional(readOnly = true)
    public PageDocumentDraftInfo version(long pageId, int version) {
        return pages.version(pageId, version);
    }

    @Override
    @Transactional(timeout = 5)
    public PagePublication publish(long pageId, int expectedVersion, long actorMemberId) {
        requireAuthor(actorMemberId);
        var page = pages.lockForWrite(pageId);
        page.requireLatestVersion(expectedVersion);
        return pages.findPublication(page.id(), expectedVersion).orElseGet(() -> {
            var version = pages.requireVersion(page.id(), expectedVersion);
            validateStoredVersion(version);
            return pages.recordPublication(version, actorMemberId);
        });
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PagePublication> publicationHistory(long pageId, int page, int size) {
        return pages.publicationHistory(pageId, page, size);
    }

    @Override
    @Transactional(timeout = 5)
    public PageDocumentDraftInfo restorePublication(long pageId, int sourceVersion, int expectedVersion, long actorMemberId) {
        requireAuthor(actorMemberId);
        var page = pages.lockForWrite(pageId);
        page.requireLatestVersion(expectedVersion);
        var source = pages.findPublication(page.id(), sourceVersion)
            .orElseThrow(() -> new PageDocumentException(PageDocumentException.Reason.NOT_FOUND));
        var version = pages.requireVersion(source.pageId(), source.version());
        if (source.version() == page.latestVersion()) {
            return new PageDocumentDraftInfo(page.slug().value(), version);
        }
        var draft = validateStoredVersion(version);
        return pages.appendToLockedPage(page, expectedVersion, draft, actorMemberId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PageVersion> findVersion(String slug, int version) {
        return pages.findVersion(new PageSlug(slug), version);
    }

    private PageDraft validateDraft(String title, String documentJson, long authoredBy) {
        requireAuthor(authoredBy);
        return validateDocument(title, documentJson);
    }

    private static void requireAuthor(long authoredBy) {
        if (authoredBy <= 0) {
            throw new PageDocumentException(PageDocumentException.Reason.AUTHOR);
        }
    }

    private PageDraft validateStoredVersion(PageVersion version) {
        var draft = validateDocument(version.title(), version.documentJson());
        if (draft.schemaVersion() != version.schemaVersion()) {
            throw new PageDocumentException(PageDocumentException.Reason.SCHEMA_VERSION);
        }
        requirePageImages(version.pageId(), draft);
        return draft;
    }

    /** 생성 · 저장 · 게시 · 복원이 함께 쓰는 쓰기 검증. 스키마 2 쓰기 설정이 닫혀 있으면 네 경로 모두 스키마 2 문서를 미지원 스키마로 거절한다. */
    private PageDraft validateDocument(String title, String documentJson) {
        PageDraft draft = PageDraft.parse(title, documentJson, properties.schemaV2WriteEnabled());
        var foundProducts = products.findAllIncludingHidden(draft.productIds());
        if (foundProducts.size() != draft.productIds().size() || foundProducts.values().stream().anyMatch(product -> product.isDeleted())) {
            throw new PageDocumentException(PageDocumentException.Reason.PRODUCT_REFERENCE);
        }
        if (!looks.existingIds(draft.lookIds()).containsAll(draft.lookIds())) {
            throw new PageDocumentException(PageDocumentException.Reason.LOOK_REFERENCE);
        }
        return draft;
    }

    /** 이미지 블록은 같은 페이지가 소유한 이미지 자산만 가리킨다. 이미지가 없는 문서는 자산 원장을 조회하지 않는다. */
    private void requirePageImages(long pageId, PageDraft draft) {
        Set<UUID> assetIds = draft.assetIds();
        if (!assetIds.isEmpty() && !pages.findImageAssetIds(pageId, assetIds).containsAll(assetIds)) {
            throw new PageDocumentException(PageDocumentException.Reason.ASSET_REFERENCE);
        }
    }
}
