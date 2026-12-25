package com.commercefoundry.domainlayer.member.adapter.in.web.dto.request;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.validation.ValidNormalizedEmailLength;
import com.commercefoundry.domainlayer.member.application.exception.MemberValidationMessage;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "고객 비밀번호 재설정 링크 요청")
public record CustomerPasswordResetLinkRequest(

    @Schema(description = "가입한 이메일 — 대소문자를 가리지 않는다", example = "customer@example.com")
    @NotBlank(message = MemberValidationMessage.EMAIL_REQUIRED)
    @Size(max = Member.EMAIL_MAX_LENGTH, message = MemberValidationMessage.EMAIL_LENGTH_INVALID)
    @ValidNormalizedEmailLength(message = MemberValidationMessage.EMAIL_LENGTH_INVALID)
    @Email(regexp = MemberRequestPatterns.EMAIL, message = MemberValidationMessage.EMAIL_FORMAT_INVALID)
    String email
) {

    /** 이메일 원문을 싣지 않는다 — 로그 · 예외 메시지로 새지 않게 ({@code coding-conventions.md} §8). */
    @Override
    public String toString() {
        return "CustomerPasswordResetLinkRequest[]";
    }
}
