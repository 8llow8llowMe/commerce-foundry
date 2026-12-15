package com.commercefoundry.domainlayer.knowledge.adapter.in.web.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;

public final class KnowledgeFaqResponses {

    private KnowledgeFaqResponses() {
    }

    public record Faq(
        @Schema(description = "FAQ 문서 아이디")
        String documentId,

        @Schema(description = "현재 게시 리비전 번호 (게시본이 바뀌면 증가한다)")
        int revisionNumber,

        @Schema(description = "카테고리")
        CodeNameDescriptionMetadata category,

        @Schema(description = "질문 (plain text — HTML 로 해석하지 않는다)")
        String question,

        @Schema(description = "답변 (plain text — HTML 로 해석하지 않는다)")
        String answer
    ) {
        @Override
        public String toString() {
            return "Faq[documentId=" + documentId + ", revisionNumber=" + revisionNumber + ", redacted]";
        }
    }
}
