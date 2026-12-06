package com.commercefoundry.domainlayer.pagedocument.application.service;

import com.commercefoundry.domainlayer.look.application.service.processor.LookProcessor;
import com.commercefoundry.domainlayer.pagedocument.application.info.PageDocumentDraftInfo;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentUseCase;
import com.commercefoundry.domainlayer.pagedocument.application.service.processor.PageDocumentProcessor;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDraft;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersionSummary;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductLookupProcessor;
import java.util.Optional;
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

    @Override
    @Transactional
    public PageVersion create(String slug, String title, String documentJson, long authoredBy) {
        PageSlug pageSlug = new PageSlug(slug);
        return pages.create(pageSlug, validateDraft(title, documentJson, authoredBy), authoredBy);
    }

    @Override
    @Transactional(timeout = 5)
    public PageVersion append(String slug, int expectedVersion, String title, String documentJson, long authoredBy) {
        PageSlug pageSlug = new PageSlug(slug);
        return pages.append(pageSlug, expectedVersion, validateDraft(title, documentJson, authoredBy), authoredBy);
    }

    @Override
    @Transactional(timeout = 5)
    public PageDocumentDraftInfo append(long pageId, int expectedVersion, String title, String documentJson, long authoredBy) {
        return pages.append(pageId, expectedVersion, validateDraft(title, documentJson, authoredBy), authoredBy);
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
    @Transactional(readOnly = true)
    public Optional<PageVersion> findVersion(String slug, int version) {
        return pages.findVersion(new PageSlug(slug), version);
    }

    private PageDraft validateDraft(String title, String documentJson, long authoredBy) {
        if (authoredBy <= 0) {
            throw new PageDocumentException(PageDocumentException.Reason.AUTHOR);
        }
        PageDraft draft = PageDraft.parse(title, documentJson);
        var foundProducts = products.findAllIncludingHidden(draft.productIds());
        if (foundProducts.size() != draft.productIds().size() || foundProducts.values().stream().anyMatch(product -> product.isDeleted())) {
            throw new PageDocumentException(PageDocumentException.Reason.PRODUCT_REFERENCE);
        }
        if (!looks.existingIds(draft.lookIds()).containsAll(draft.lookIds())) {
            throw new PageDocumentException(PageDocumentException.Reason.LOOK_REFERENCE);
        }
        return draft;
    }
}
