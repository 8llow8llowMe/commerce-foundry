package com.commercefoundry.domainlayer.member.adapter.in.web.dto.request;

import com.commercefoundry.domainlayer.member.application.exception.MemberValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 새 비밀번호 규칙은 회원가입({@link SignUpRequest})과 같다. */
@Schema(description = "고객 비밀번호 재설정 요청")
public record CustomerPasswordResetRequest(

    @Schema(description = "메일 링크 프래그먼트(#token=)의 일회용 재설정 토큰")
    @NotBlank(message = MemberValidationMessage.CUSTOMER_PASSWORD_RESET_TOKEN_REQUIRED)
    String token,

    @Schema(description = "새 비밀번호 — 8~64자. 영문 · 숫자를 1자 이상씩 포함하고, 공백 없이 영문 · 숫자 · 특수문자(ASCII)만", example = "new-password-2026!")
    @NotBlank(message = MemberValidationMessage.PASSWORD_REQUIRED)
    @Size(min = 8, max = 64, message = MemberValidationMessage.PASSWORD_LENGTH_INVALID)
    @Pattern(regexp = MemberRequestPatterns.PASSWORD, message = MemberValidationMessage.PASSWORD_FORMAT_INVALID)
    String newPassword
) {

    /** 토큰 · 비밀번호 원문을 싣지 않는다 — 로그 · 예외 메시지로 새지 않게 ({@code coding-conventions.md} §8). */
    @Override
    public String toString() {
        return "CustomerPasswordResetRequest[]";
    }
}
