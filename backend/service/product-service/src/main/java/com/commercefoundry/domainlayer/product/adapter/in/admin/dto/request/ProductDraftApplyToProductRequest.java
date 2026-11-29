package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyToProductCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.HashSet;
import java.util.List;

/**
 * AI 상품 초안의 기존 상품 적용 본문 (#797). 상품명 · 요약 · 상세설명 검증은 상품 기본 정보 수정({@code PUT /api/v1/admin/products/{productId}/header})과 같다.
 * 판매 상태 · 공개 여부 · 영문 칸은 받지 않는다 — 상품의 현재 값을 그대로 둔다.
 */
@Schema(description = "AI 상품 초안을 기존 상품에 적용 — 운영자가 검토한 상품명 · 요약 · 상세설명")
public record ProductDraftApplyToProductRequest(

    @Schema(description = "대상 상품 아이디", example = "1234567890123456789", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = ProductValidationMessage.DRAFT_APPLY_INVALID)
    @Positive(message = ProductValidationMessage.DRAFT_APPLY_INVALID)
    Long productId,

    @Schema(description = "운영자가 보고 있던 상품 버전(상품 상세 응답의 version) — 그 사이 상품이 바뀌었으면 409", example = "3",
        requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = ProductValidationMessage.DRAFT_APPLY_INVALID)
    @PositiveOrZero(message = ProductValidationMessage.DRAFT_APPLY_INVALID)
    Long version,

    @Schema(description = "상품명(국문)", example = "생활한복 저고리", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = ProductValidationMessage.PRODUCT_NAME_REQUIRED)
    @Size(max = 100, message = ProductValidationMessage.PRODUCT_NAME_SIZE_MAX)
    @Pattern(regexp = ProductValidationMessage.PLAIN_TEXT, message = ProductValidationMessage.PRODUCT_NAME_INVALID_CHARACTER)
    String name,

    @Schema(description = "요약(국문) — 비우면 지운다")
    @Size(max = 200, message = ProductValidationMessage.PRODUCT_SUMMARY_INVALID)
    @Pattern(regexp = ProductValidationMessage.PLAIN_TEXT, message = ProductValidationMessage.PRODUCT_SUMMARY_INVALID)
    String summary,

    @Schema(description = "상세설명 HTML(국문) — 상품 수정과 같은 정제를 거친다")
    @Size(max = 200_000, message = ProductValidationMessage.PRODUCT_DESCRIPTION_HTML_SIZE_MAX)
    String descriptionHtml,

    @Schema(description = "운영자가 확인한 속성 코드 — 초안 result.unconfirmedFacts 의 code 를 모두 보내야 적용된다", example = "[\"MATERIALS\"]")
    @Size(max = 5, message = ProductValidationMessage.DRAFT_APPLY_INVALID)
    List<@NotBlank(message = ProductValidationMessage.DRAFT_APPLY_INVALID)
        @Size(max = 40, message = ProductValidationMessage.DRAFT_APPLY_INVALID) String> confirmedFacts
) {

    /** 상세설명 원문은 로그에 싣지 않는다. */
    @Override
    public String toString() {
        return "ProductDraftApplyToProductRequest[productId=" + productId + ", version=" + version + "]";
    }

    public ProductDraftApplyToProductCommand toCommand(long draftId, long actorMemberId) {
        return new ProductDraftApplyToProductCommand(draftId, actorMemberId, productId, version, name.strip(),
            summary == null || summary.isBlank() ? null : summary.strip(), descriptionHtml,
            confirmedFacts == null ? null : new HashSet<>(confirmedFacts));
    }
}
