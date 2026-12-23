package com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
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

    @Schema(description = "결과 파일의 이미지를 모두 보고 고객 개인정보가 없음을 확인했는지 여부. true 만 받습니다", example = "true")
    @NotNull(message = MigrationValidationMessage.PRIVACY_REVIEW_REQUIRED)
    @AssertTrue(message = MigrationValidationMessage.PRIVACY_REVIEW_REQUIRED)
    @JsonDeserialize(using = BooleanTokenOnly.class)
    Boolean privacyReviewed
) {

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
