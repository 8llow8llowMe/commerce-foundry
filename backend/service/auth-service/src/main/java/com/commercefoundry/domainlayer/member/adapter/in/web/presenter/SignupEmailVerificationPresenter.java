package com.commercefoundry.domainlayer.member.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SignupEmailVerificationResponse;
import com.commercefoundry.domainlayer.member.application.info.SignupEmailVerificationInfo;
import org.springframework.stereotype.Component;

@Component
public class SignupEmailVerificationPresenter {

    public SignupEmailVerificationResponse toResponse(SignupEmailVerificationInfo info) {
        return new SignupEmailVerificationResponse(info.emailVerificationToken(), info.expiresIn());
    }
}
