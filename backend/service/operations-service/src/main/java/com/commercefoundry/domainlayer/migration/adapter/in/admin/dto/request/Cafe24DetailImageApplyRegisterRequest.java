package com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationValidationMessage;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

@Schema(description = "상세 이미지 반영 작업 등록 요청")
public record Cafe24DetailImageApplyRegisterRequest(

    @Schema(description = "성공한 상세 이미지 가져오기 작업 아이디", example = "4611686018427387905", type = "string")
    @NotNull(message = MigrationValidationMessage.TRANSFER_JOB_ID_REQUIRED)
    @Positive(message = MigrationValidationMessage.TRANSFER_JOB_ID_POSITIVE)
    Long transferJobId,

    @Schema(description = "고른 이미지를 모두 보고 고객 개인정보가 없음을 확인했는지 여부. true 만 받습니다", example = "true")
    @NotNull(message = MigrationValidationMessage.PRIVACY_REVIEW_REQUIRED)
    @AssertTrue(message = MigrationValidationMessage.PRIVACY_REVIEW_REQUIRED)
    @JsonDeserialize(using = BooleanTokenOnly.class)
    Boolean privacyReviewed,

    @Schema(description = "반영할 이미지의 원본 해시(소문자 64자리 16진수, 1~60개). 확인 주소 응답의 images[].sourceSha256 입니다. 고르지 않은 이미지는 공개하지 않습니다",
        example = "[\"0000000000000000000000000000000000000000000000000000000000000001\"]")
    @NotEmpty(message = MigrationValidationMessage.SOURCE_SHA256S_REQUIRED)
    @Size(max = Cafe24DetailImageProperties.MAX_SOURCES_LIMIT, message = MigrationValidationMessage.SOURCE_SHA256S_SIZE_MAX)
    List<String> sourceSha256s
) {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /**
     * 원소마다 제약을 걸지 않고 목록을 한 번에 본다. 원소 제약은 개수 상한을 넘은 목록에도 틀린 원소마다 오류를 하나씩 만들어,
     * 아주 긴 목록 하나로 오류를 모으고 정렬하는 비용이 크게 는다. 상한을 넘은 목록은 {@code @Size} 가 알린다.
     */
    @Schema(hidden = true)
    @AssertTrue(message = MigrationValidationMessage.SOURCE_SHA256_FORMAT)
    public boolean isSourceSha256sFormatted() {
        return sourceSha256s == null || sourceSha256s.size() > Cafe24DetailImageProperties.MAX_SOURCES_LIMIT
            || sourceSha256s.stream().allMatch(hash -> hash != null && SHA256.matcher(hash).matches());
    }

    /** 형식이 틀리면 형식만 알린다. */
    @Schema(hidden = true)
    @AssertTrue(message = MigrationValidationMessage.SOURCE_SHA256_DUPLICATED)
    public boolean isSourceSha256sDistinct() {
        return sourceSha256s == null || sourceSha256s.size() > Cafe24DetailImageProperties.MAX_SOURCES_LIMIT || !isSourceSha256sFormatted()
            || new HashSet<>(sourceSha256s).size() == sourceSha256s.size();
    }

    @Override
    public String toString() {
        return "Cafe24DetailImageApplyRegisterRequest[transferJobId=" + transferJobId + ", sourceSha256s="
            + (sourceSha256s == null ? 0 : sourceSha256s.size()) + "]";
    }

    /** JSON {@code true} · {@code false} 토큰만 받는다. 문자열이나 숫자를 확인으로 바꾸지 않는다. null 은 이 deserializer 를 거치지 않는다. */
    public static final class BooleanTokenOnly extends ValueDeserializer<Boolean> {

        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) {
            return switch (parser.currentToken()) {
                case VALUE_TRUE -> true;
                case VALUE_FALSE -> false;
                default -> (Boolean) context.handleUnexpectedToken(Boolean.class, parser);
            };
        }
    }
}
