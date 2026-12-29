package com.commercefoundry.domainlayer.member.application.info;

public record SignupEmailVerificationInfo(String emailVerificationToken, long expiresIn) {

    @Override
    public String toString() {
        return "SignupEmailVerificationInfo[expiresIn=" + expiresIn + "]";
    }
}
