package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("auth.signup-email-verification")
public record SignupEmailVerificationProperties(boolean enabled) {
}
