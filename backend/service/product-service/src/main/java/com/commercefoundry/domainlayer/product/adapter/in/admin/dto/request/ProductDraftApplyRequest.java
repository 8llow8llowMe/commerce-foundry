package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.HashSet;
import java.util.List;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * AI 상품 초안 적용 본문 (#359 C2). {@code product} 는 상품 등록({@code POST /api/v1/admin/products})과 같은 모양 · 검증이고 이미지는 보내지 않는다 —
 * 초안에 고정한 이미지를 그 순서 · 유형으로 서버가 붙인다(D15). 대체 텍스트는 초안 이미지마다 하나다.
 */
@Schema(description = "AI 상품 초안 적용 — 운영자가 검토한 최종 값")
public record ProductDraftApplyRequest(

    @Schema(description = "운영자가 검토한 회차(초안 응답의 generationNo, 1~3)", example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
    @JsonDeserialize(using = GenerationNoDeserializer.class)
    @NotNull(message = ProductValidationMessage.DRAFT_APPLY_GENERATION_REQUIRED)
    @Min(value = 1, message = ProductValidationMessage.DRAFT_APPLY_GENERATION_RANGE)
    @Max(value = 3, message = ProductValidationMessage.DRAFT_APPLY_GENERATION_RANGE)
    Integer generationNo,

    @Schema(description = "검토한 상품 등록 값 — 상품 등록 본문과 같다. images 는 보내지 않는다(초안 이미지를 서버가 붙인다)",
        requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = ProductValidationMessage.DRAFT_APPLY_INVALID)
    @Valid
    ProductCreateRequest product,

    @Schema(description = "초안 이미지마다 대체 텍스트(200자 이하 한 줄, 없으면 null) — 초안 응답 images 와 같은 순서 · 개수. 이미지가 없으면 빈 배열")
    @Size(max = 8, message = ProductValidationMessage.DRAFT_APPLY_INVALID)
    List<@Size(max = 200, message = ProductValidationMessage.DRAFT_APPLY_INVALID)
        @Pattern(regexp = ProductValidationMessage.PLAIN_TEXT, message = ProductValidationMessage.DRAFT_APPLY_INVALID) String> imageAltTexts,

    @Schema(description = "운영자가 확인한 속성 코드 — 초안 result.unconfirmedFacts 의 code(MATERIALS · CARE_NOTES · MEASUREMENTS · ORIGIN · CERTIFICATIONS)를 모두 보내야 적용된다",
        example = "[\"MATERIALS\"]")
    @Size(max = 5, message = ProductValidationMessage.DRAFT_APPLY_INVALID)
    List<@NotBlank(message = ProductValidationMessage.DRAFT_APPLY_INVALID)
        @Size(max = 40, message = ProductValidationMessage.DRAFT_APPLY_INVALID) String> confirmedFacts
) {

    static final class GenerationNoDeserializer extends ValueDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "generationNo must be an integer");
            }
            return parser.getIntValue();
        }
    }

    /** 적용 화면에서는 새 업로드를 받지 않는다(D15). */
    @Schema(hidden = true)
    @AssertTrue(message = ProductValidationMessage.DRAFT_APPLY_INVALID)
    public boolean isWithoutUploadedImages() {
        return product == null || product.images() == null || product.images().isEmpty();
    }

    public ProductDraftApplyCommand toCommand(long draftId, long actorMemberId) {
        List<String> altTexts = imageAltTexts == null ? List.of()
            : imageAltTexts.stream().map(text -> text == null || text.isBlank() ? null : text.strip()).toList();
        return new ProductDraftApplyCommand(draftId, actorMemberId, generationNo, product.toCommand(actorMemberId), altTexts,
            confirmedFacts == null ? null : new HashSet<>(confirmedFacts));
    }
}
