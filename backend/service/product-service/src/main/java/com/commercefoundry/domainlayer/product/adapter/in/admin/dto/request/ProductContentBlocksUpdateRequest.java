package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.product.application.command.ProductContentBlocksUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductEditValidationMessage;
import com.commercefoundry.domainlayer.product.application.exception.ProductValidationMessage;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * {@code PUT /api/v1/admin/products/{productId}/content-blocks} — 상세 콘텐츠 블록 전체 교체 (#810). 배열 위치가 노출 순서이고 빈 배열은 블록을 모두 지운다.
 * 유형과 착용 정보의 관계(FIT 에만 fit)는 칸 사이 규칙이라 Processor 가 {@code PRODUCT_005} 로, 이미지 소속은 {@code PRODUCT_006} 로 본다.
 */
@Schema(description = "상품 상세 콘텐츠 블록 전체 교체 요청")
public record ProductContentBlocksUpdateRequest(
    @Schema(description = "편집용 상세의 상품 버전", example = "3", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = ProductEditValidationMessage.VERSION_REQUIRED_OR_MIN)
    @PositiveOrZero(message = ProductEditValidationMessage.VERSION_REQUIRED_OR_MIN)
    Long version,

    @Schema(description = "블록 전체 (0~10개). 배열 순서가 노출 순서, 빈 배열은 전체 삭제", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = ProductEditValidationMessage.CONTENT_BLOCKS_SIZE)
    @Size(max = 10, message = ProductEditValidationMessage.CONTENT_BLOCKS_SIZE)
    List<@NotNull(message = ProductEditValidationMessage.CONTENT_BLOCKS_SIZE) @Valid Block> blocks
) {

    public ProductContentBlocksUpdateCommand toCommand(long productId, long actorMemberId) {
        return new ProductContentBlocksUpdateCommand(productId, version, actorMemberId, blocks.stream().map(Block::toCommand).toList());
    }

    @Schema(description = "콘텐츠 블록 하나")
    public record Block(
        @Schema(description = "CRAFT(제작 공정) · MATERIAL(소재) · FIT(체형별 착용 정보). 같은 유형을 여러 번 둘 수 있다", example = "CRAFT",
            requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = ProductEditValidationMessage.CONTENT_BLOCK_TYPE_REQUIRED)
        ProductContentBlockType type,

        @Schema(description = "제목 (1~60자, 한 줄)", example = "손바느질로 마감한 깃", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = ProductEditValidationMessage.CONTENT_BLOCK_TITLE_INVALID)
        @Size(max = 60, message = ProductEditValidationMessage.CONTENT_BLOCK_TITLE_INVALID)
        @Pattern(regexp = ProductValidationMessage.PLAIN_TEXT, message = ProductEditValidationMessage.CONTENT_BLOCK_TITLE_INVALID)
        String title,

        @Schema(description = "영문 제목 (60자 이하). 비우면 null — 고객 영문 요청은 한국어 제목을 쓴다", example = "Hand-finished collar", nullable = true)
        @Size(max = 60, message = ProductEditValidationMessage.CONTENT_BLOCK_TITLE_EN_INVALID)
        @Pattern(regexp = ProductValidationMessage.PLAIN_TEXT, message = ProductEditValidationMessage.CONTENT_BLOCK_TITLE_EN_INVALID)
        String titleEn,

        @Schema(description = "본문 HTML (5000자 이하). 상품 설명과 같은 허용 목록으로 정제해 저장한다", example = "<p>깃은 손으로 감쳐 마감했습니다.</p>", nullable = true)
        @Size(max = 5000, message = ProductEditValidationMessage.CONTENT_BLOCK_BODY_HTML_SIZE_MAX)
        String bodyHtml,

        @Schema(description = "영문 본문 HTML (5000자 이하). 비우면 고객 영문 요청은 한국어 본문을 쓴다", nullable = true)
        @Size(max = 5000, message = ProductEditValidationMessage.CONTENT_BLOCK_BODY_HTML_SIZE_MAX)
        String bodyHtmlEn,

        @Schema(description = "블록 이미지 — 이 상품의 갤러리 이미지 아이디 (0~4개, 고른 순서가 노출 순서). 대표 이미지 · 영상 · 다른 상품 이미지는 400",
            example = "[\"4611686018427387905\"]", nullable = true)
        @Size(max = 4, message = ProductEditValidationMessage.CONTENT_BLOCK_IMAGE_IDS_INVALID)
        List<@NotNull(message = ProductEditValidationMessage.CONTENT_BLOCK_IMAGE_IDS_INVALID)
            @Positive(message = ProductEditValidationMessage.CONTENT_BLOCK_IMAGE_IDS_INVALID) Long> imageIds,

        @Schema(description = "착용 정보 — FIT 블록에만 보낸다(FIT 에 없거나 다른 유형에 보내면 400 PRODUCT_005)", nullable = true)
        @Valid
        Fit fit
    ) {

        ProductContentBlocksUpdateCommand.Block toCommand() {
            return new ProductContentBlocksUpdateCommand.Block(type, title.strip(), blankToNull(titleEn), blankToNull(bodyHtml), blankToNull(bodyHtmlEn),
                imageIds == null ? List.of() : List.copyOf(imageIds), fit == null ? null : fit.toCommand());
        }
    }

    @Schema(description = "착용 정보 — 운영자가 공개할 목적으로 입력하는 모델 정보")
    public record Fit(
        @Schema(description = "모델 키(cm, 100~250 정수)", example = "165", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = ProductEditValidationMessage.CONTENT_BLOCK_FIT_MODEL_HEIGHT_RANGE)
        @Min(value = 100, message = ProductEditValidationMessage.CONTENT_BLOCK_FIT_MODEL_HEIGHT_RANGE)
        @Max(value = 250, message = ProductEditValidationMessage.CONTENT_BLOCK_FIT_MODEL_HEIGHT_RANGE)
        Integer modelHeightCm,

        @Schema(description = "모델이 입은 사이즈 표시 문자열 (1~20자). 옵션 아이디가 아니다 — 옵션을 은퇴해도 그대로 남는다", example = "M",
            requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = ProductEditValidationMessage.CONTENT_BLOCK_FIT_WORN_SIZE_INVALID)
        @Size(max = 20, message = ProductEditValidationMessage.CONTENT_BLOCK_FIT_WORN_SIZE_INVALID)
        @Pattern(regexp = ProductValidationMessage.PLAIN_TEXT, message = ProductEditValidationMessage.CONTENT_BLOCK_FIT_WORN_SIZE_INVALID)
        String wornSize,

        @Schema(description = "착용 메모 (200자 이하, 한 줄)", example = "어깨가 넓은 편이라 한 치수 크게 입었습니다", nullable = true)
        @Size(max = 200, message = ProductEditValidationMessage.CONTENT_BLOCK_FIT_NOTE_INVALID)
        @Pattern(regexp = ProductValidationMessage.PLAIN_TEXT, message = ProductEditValidationMessage.CONTENT_BLOCK_FIT_NOTE_INVALID)
        String note,

        @Schema(description = "영문 착용 메모 (200자 이하, 한 줄). 비우면 고객 영문 요청은 한국어 메모를 쓴다", nullable = true)
        @Size(max = 200, message = ProductEditValidationMessage.CONTENT_BLOCK_FIT_NOTE_INVALID)
        @Pattern(regexp = ProductValidationMessage.PLAIN_TEXT, message = ProductEditValidationMessage.CONTENT_BLOCK_FIT_NOTE_INVALID)
        String noteEn
    ) {

        ProductContentBlocksUpdateCommand.Fit toCommand() {
            return new ProductContentBlocksUpdateCommand.Fit(modelHeightCm, wornSize.strip(), blankToNull(note), blankToNull(noteEn));
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
