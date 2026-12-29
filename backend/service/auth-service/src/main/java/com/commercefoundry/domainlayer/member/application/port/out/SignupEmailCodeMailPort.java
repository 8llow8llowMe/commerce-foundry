package com.commercefoundry.domainlayer.member.application.port.out;

import java.time.Duration;

public interface SignupEmailCodeMailPort {

    void send(String recipient, String code, Duration validFor);
}
