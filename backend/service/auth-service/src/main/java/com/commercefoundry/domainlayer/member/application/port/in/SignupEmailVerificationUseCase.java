package com.commercefoundry.domainlayer.member.application.port.in;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SignupEmailVerificationResponse;

public interface SignupEmailVerificationUseCase {

    void requestCode(String email, String clientSubject);

    SignupEmailVerificationResponse verify(String email, String code, String clientSubject);
}
