package com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

public record PageDocumentWebResponse(
    @Schema(description = "게시한 버전의 JSON 문서 원문 문자열", example = "{\"schemaVersion\":1,\"blocks\":[]}")
    String documentJson
) {
}
