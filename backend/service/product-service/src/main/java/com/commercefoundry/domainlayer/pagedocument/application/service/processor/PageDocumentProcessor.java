package com.commercefoundry.domainlayer.pagedocument.application.service.processor;

import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageDocumentRepositoryPort;
import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDraft;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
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
    public PageVersion append(PageSlug slug, int expectedVersion, PageDraft draft, long authoredBy) {
        Page page = repository.findBySlugForUpdate(slug)
            .orElseThrow(() -> new PageDocumentException(PageDocumentException.Reason.NOT_FOUND));
        Page next = page.append(expectedVersion);
        repository.updateLatestVersion(next);
        return insertVersion(next, draft, authoredBy);
    }

    public Optional<PageVersion> findVersion(PageSlug slug, int version) {
        return repository.findVersion(slug, version);
    }

    private PageVersion insertVersion(Page page, PageDraft draft, long authoredBy) {
        var version = new PageVersion(page.id(), page.latestVersion(), draft.title(), draft.schemaVersion(),
            draft.documentJson(), authoredBy, clock.instant().truncatedTo(ChronoUnit.MICROS));
        repository.insertVersion(version);
        return version;
    }
}
