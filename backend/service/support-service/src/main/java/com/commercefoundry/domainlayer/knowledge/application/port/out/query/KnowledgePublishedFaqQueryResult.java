package com.commercefoundry.domainlayer.knowledge.application.port.out.query;

import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;

/** 고객 FAQ 목록 한 행. 현재 게시 포인터가 가리키는 승인·게시 FAQ 리비전만 담는다. */
public record KnowledgePublishedFaqQueryResult(long documentId, int revisionNumber, KnowledgeCategory category, String title, String body) {
    @Override
    public String toString() {
        return "KnowledgePublishedFaqQueryResult[documentId=" + documentId + ", revisionNumber=" + revisionNumber + ", category=" + category
            + ", title=<redacted>, body=<redacted>]";
    }
}
