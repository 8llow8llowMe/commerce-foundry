package com.commercefoundry.domainlayer.knowledge.application.info;

import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;

public record KnowledgeFaqInfo(long documentId, int revisionNumber, KnowledgeCategory category, String question, String answer) {
    @Override
    public String toString() {
        return "KnowledgeFaqInfo[documentId=" + documentId + ", revisionNumber=" + revisionNumber + ", category=" + category
            + ", question=<redacted>, answer=<redacted>]";
    }
}
