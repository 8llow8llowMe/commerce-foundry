package com.commercefoundry.domainlayer.knowledge.adapter.out.persistence.repository.custom;

import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeFaqEvidence;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeFaqKeyword;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeSearchCriteria;
import com.commercefoundry.domainlayer.knowledge.application.port.out.query.KnowledgePublishedFaqQueryResult;
import com.commercefoundry.domainlayer.knowledge.application.port.out.query.KnowledgeSearchQueryResult;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface KnowledgeSearchCustomRepository {
    List<KnowledgeSearchQueryResult> search(KnowledgeSearchCriteria criteria, Instant cutoff);
    List<KnowledgeFaqEvidence> findPublishedFaqTitles(KnowledgeLocale locale, Instant cutoff, int limit);
    Page<KnowledgePublishedFaqQueryResult> findPublishedFaqs(
        KnowledgeLocale locale, KnowledgeCategory category, KnowledgeFaqKeyword keyword, Instant cutoff, Pageable pageable);
}
