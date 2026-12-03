package com.commercefoundry.domainlayer.knowledge.domain.model;

/** 현재 게시된 FAQ의 제한된 후보 표현. 확정 트랜잭션에서 게시 본문을 확인한다. */
public record KnowledgeFaqEvidence(long documentId, int revisionNumber, String title) {

    @Override
    public String toString() {
        return "KnowledgeFaqEvidence[documentId=" + documentId + ", revisionNumber=" + revisionNumber + "]";
    }
}
