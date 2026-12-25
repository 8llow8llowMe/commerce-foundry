package com.commercefoundry.domainlayer.knowledge.application.port.out;

import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeFaqEvidence;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeFaqKeyword;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeSearchCriteria;
import com.commercefoundry.domainlayer.knowledge.application.port.out.query.KnowledgePublishedFaqQueryResult;
import com.commercefoundry.domainlayer.knowledge.application.port.out.query.KnowledgeSearchQueryResult;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.application.port.out.query.KnowledgeSummaryQueryResult;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeDocument;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeRevision;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;

public interface KnowledgeRepositoryPort {

    List<KnowledgeSearchQueryResult> search(KnowledgeSearchCriteria criteria, Instant cutoff);
    List<KnowledgeFaqEvidence> findPublishedFaqTitles(KnowledgeLocale locale, Instant cutoff, int limit);

    /**
     * 고객 FAQ 목록 한 페이지. 현재 게시 · 승인 · 유효기간 안의 FAQ 유형만 나가며 category 는 선택이다.
     * keyword 가 {@code null} 이면 검색 없이 문서 아이디 오름차순이다. 값이 있으면 낱말이 하나 이상이어야 하고, 모든 낱말이 질문 또는 답변에
     * 들어 있는 것만 질문에 든 낱말 수 내림차순, 같으면 문서 아이디 오름차순으로 돌려준다.
     */
    Page<KnowledgePublishedFaqQueryResult> findPublishedFaqs(
        KnowledgeLocale locale, KnowledgeCategory category, KnowledgeFaqKeyword keyword, Instant cutoff, int page, int size);

    Page<KnowledgeSummaryQueryResult> findAdminSummaries(KnowledgeType type, KnowledgeLocale locale, int page, int size);

    Optional<KnowledgeDocument> findDocument(long id);
    Optional<KnowledgeDocument> lockPublishedDocument(long id);

    Optional<KnowledgeRevision> findRevision(long documentId, int revisionNumber);

    KnowledgeDocument saveDocument(KnowledgeDocument document);

    KnowledgeRevision saveRevision(KnowledgeRevision revision);

    List<KnowledgeRevision> findPublished(KnowledgeLocale locale, Instant now, int limit);
}
