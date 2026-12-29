package com.commercefoundry.domainlayer.member.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

public record SignupEmailVerificationResponse(
    @Schema(description = "정규화 이메일에 묶인 일회용 가입 증표") String emailVerificationToken,
    @Schema(description = "가입 증표 유효 시간(초)", example = "300") long expiresIn
) {

    @Override
    public String toString() {
        return "SignupEmailVerificationResponse[expiresIn=" + expiresIn + "]";
    }
}
