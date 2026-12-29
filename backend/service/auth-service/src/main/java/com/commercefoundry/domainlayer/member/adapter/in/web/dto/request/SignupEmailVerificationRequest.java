package com.commercefoundry.domainlayer.member.adapter.in.web.dto.request;

import com.commercefoundry.domainlayer.member.adapter.in.support.NewMemberEmail;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.validation.ValidNormalizedEmailLength;
import com.commercefoundry.domainlayer.member.application.exception.MemberValidationMessage;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record SignupEmailVerificationRequest(
    @NotBlank(message = MemberValidationMessage.EMAIL_REQUIRED)
    @Size(max = Member.EMAIL_MAX_LENGTH, message = MemberValidationMessage.EMAIL_LENGTH_INVALID)
    @ValidNormalizedEmailLength(message = MemberValidationMessage.EMAIL_LENGTH_INVALID)
    @NewMemberEmail(regexp = MemberRequestPatterns.EMAIL, message = MemberValidationMessage.EMAIL_FORMAT_INVALID)
    String email,

    @NotBlank(message = MemberValidationMessage.SIGNUP_EMAIL_CODE_FORMAT)
    @Pattern(regexp = "[0-9]{6}", message = MemberValidationMessage.SIGNUP_EMAIL_CODE_FORMAT)
    String code
) {

    @Override
    public String toString() {
        return "SignupEmailVerificationRequest";
    }
}
