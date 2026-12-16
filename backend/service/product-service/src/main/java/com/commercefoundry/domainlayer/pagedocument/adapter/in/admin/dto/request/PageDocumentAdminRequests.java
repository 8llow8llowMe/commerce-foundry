package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

public final class PageDocumentAdminRequests {
    private PageDocumentAdminRequests() {
    }

    public record Create(
        @Schema(description = "생성 뒤 고정되는 페이지 slug", example = "sample-page")
        @NotBlank(message = PageDocumentValidationMessage.SLUG_REQUIRED)
        @JsonDeserialize(using = TextOnly.class) String slug,

        @Schema(description = "초안 제목", example = "예시 페이지")
        @NotBlank(message = PageDocumentValidationMessage.TITLE_REQUIRED)
        @JsonDeserialize(using = TextOnly.class) String title,

        @Schema(description = "JSON 문서 원문 문자열. UTF-8 최대 64 KiB", example = "{\"schemaVersion\":1,\"blocks\":[]}")
        @NotBlank(message = PageDocumentValidationMessage.DOCUMENT_REQUIRED)
        @JsonDeserialize(using = TextOnly.class) String documentJson
    ) {
    }

    public record Save(
        @Schema(description = "마지막으로 조회하거나 저장한 초안 버전", example = "1")
        @NotNull(message = PageDocumentValidationMessage.VERSION_POSITIVE)
        @Positive(message = PageDocumentValidationMessage.VERSION_POSITIVE)
        @JsonDeserialize(using = IntegerOnly.class) Integer expectedVersion,

        @Schema(description = "전체 교체할 제목", example = "수정된 예시")
        @NotBlank(message = PageDocumentValidationMessage.TITLE_REQUIRED)
        @JsonDeserialize(using = TextOnly.class) String title,

        @Schema(description = "전체 교체할 JSON 문서 원문 문자열. UTF-8 최대 64 KiB")
        @NotBlank(message = PageDocumentValidationMessage.DOCUMENT_REQUIRED)
        @JsonDeserialize(using = TextOnly.class) String documentJson
    ) {
    }

    public record VersionCondition(
        @Schema(description = "마지막으로 확인한 최신 초안 버전", example = "2")
        @NotNull(message = PageDocumentValidationMessage.VERSION_POSITIVE)
        @Positive(message = PageDocumentValidationMessage.VERSION_POSITIVE)
        @JsonDeserialize(using = IntegerOnly.class) Integer expectedVersion
    ) {
    }

    public record ImageUpload(
        @Schema(description = "올릴 이미지 MIME. JPEG · PNG · WebP", example = "image/webp")
        @NotNull(message = PageDocumentValidationMessage.IMAGE_TYPE_REQUIRED)
        @Pattern(regexp = PageDocumentValidationMessage.IMAGE_TYPE_REGEX, message = PageDocumentValidationMessage.IMAGE_TYPE_FORMAT)
        @JsonDeserialize(using = TextOnly.class) String contentType,

        @Schema(description = "올릴 파일의 바이트 수 (1~10485760)", example = "1024")
        @NotNull(message = PageDocumentValidationMessage.IMAGE_LENGTH_REQUIRED)
        @Min(value = 1, message = PageDocumentValidationMessage.IMAGE_LENGTH_RANGE)
        @Max(value = PageDocumentValidationMessage.IMAGE_MAX_BYTES, message = PageDocumentValidationMessage.IMAGE_LENGTH_RANGE) Long contentLength
    ) {
    }

    public static final class TextOnly extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                throw new IllegalArgumentException("Text token required");
            }
            return parser.getString();
        }
    }

    public static final class IntegerOnly extends ValueDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
                throw new IllegalArgumentException("Integer token required");
            }
            return parser.getIntValue();
        }
    }
}
