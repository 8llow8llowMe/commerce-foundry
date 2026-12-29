package com.commercefoundry.domainlayer.member.application.port.out;

import com.commercefoundry.domainlayer.member.domain.model.SignupEmailPolicy.Operation;
import java.time.Duration;
import java.util.Optional;

public interface SignupEmailVerificationStorePort {

    Optional<Duration> admit(Operation operation, String email, String clientSubject);

    Decision reserve(String email, String issuance, String code);

    void activate(String email, String issuance);

    Decision verify(String email, String code, String proofFingerprint);

    boolean consume(String email, String proofFingerprint);

    enum Outcome { ALLOWED, INVALID, LIMITED, CODE_COLLISION }

    record Decision(Outcome outcome, Duration retryAfter) {
    }
}
