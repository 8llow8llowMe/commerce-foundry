package com.commercefoundry.domainlayer.member.domain.model;

import java.time.Duration;

public final class SignupEmailPolicy {

    public static final Duration CODE_TTL = Duration.ofMinutes(10);
    public static final Duration RESEND_DELAY = Duration.ofMinutes(1);
    public static final Duration PROOF_TTL = Duration.ofMinutes(5);
    public static final int CODE_ATTEMPTS = 5;
    public static final Duration LIMIT_WINDOW = Duration.ofMinutes(10);

    private SignupEmailPolicy() {
    }

    public enum Operation {
        SEND("send", 3, 12, 200),
        VERIFY("verify", 15, 50, 1000);

        public final String key;
        public final int emailLimit;
        public final int subjectLimit;
        public final int globalLimit;

        Operation(String key, int emailLimit, int subjectLimit, int globalLimit) {
            this.key = key;
            this.emailLimit = emailLimit;
            this.subjectLimit = subjectLimit;
            this.globalLimit = globalLimit;
        }
    }
}
