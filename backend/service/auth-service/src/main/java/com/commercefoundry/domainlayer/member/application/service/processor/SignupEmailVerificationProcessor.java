package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.LoginAttemptLimitedException;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.info.SignupEmailVerificationInfo;
import com.commercefoundry.domainlayer.member.application.port.out.SignupEmailCodeMailPort;
import com.commercefoundry.domainlayer.member.application.port.out.SignupEmailVerificationStorePort;
import com.commercefoundry.domainlayer.member.application.port.out.SignupEmailVerificationStorePort.Decision;
import com.commercefoundry.domainlayer.member.application.port.out.SignupEmailVerificationStorePort.Outcome;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SignupEmailPolicy;
import com.commercefoundry.domainlayer.member.domain.model.SignupEmailPolicy.Operation;
import com.commercefoundry.global.properties.SignupEmailVerificationProperties;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SignupEmailVerificationProcessor {

    private static final Pattern CLIENT_SUBJECT = Pattern.compile("[A-Za-z0-9_-]{22}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final int MAX_CODE_GENERATIONS = 4;

    private final SignupEmailVerificationProperties properties;
    private final SignupEmailVerificationStorePort store;
    private final SignupEmailCodeMailPort mail;
    private final OpaqueTokenGenerator tokens;
    private final SecureRandom random = new SecureRandom();

    public Delivery reserve(String email, String clientSubject) {
        String canonicalEmail = admit(Operation.SEND, email, clientSubject);
        String issuance = tokens.generate();
        for (int attempt = 0; attempt < MAX_CODE_GENERATIONS; attempt++) {
            String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
            Decision decision = store.reserve(canonicalEmail, issuance, code);
            switch (decision.outcome()) {
                case ALLOWED -> { return new Delivery(canonicalEmail, issuance, code); }
                case LIMITED -> throw limited(decision.retryAfter());
                case CODE_COLLISION -> { /* 아직 유효기간이 남은 번호와 다르게 다시 뽑는다. */ }
                case INVALID -> throw new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE);
            }
        }
        throw new MemberException(MemberErrorCode.SIGNUP_EMAIL_VERIFICATION_UNAVAILABLE);
    }

    public void deliver(Delivery delivery) {
        mail.send(delivery.email(), delivery.code(), SignupEmailPolicy.CODE_TTL);
        store.activate(delivery.email(), delivery.issuance());
    }

    public SignupEmailVerificationInfo verify(String email, String code, String clientSubject) {
        String canonicalEmail = admit(Operation.VERIFY, email, clientSubject);
        String proof = tokens.generate();
        Decision decision = store.verify(canonicalEmail, code, tokens.fingerprint(proof));
        if (decision.outcome() == Outcome.LIMITED) {
            throw limited(decision.retryAfter());
        }
        if (decision.outcome() != Outcome.ALLOWED) {
            throw new MemberException(MemberErrorCode.SIGNUP_EMAIL_CODE_INVALID);
        }
        return new SignupEmailVerificationInfo(proof, SignupEmailPolicy.PROOF_TTL.toSeconds());
    }

    /** 가입 저장·해시보다 먼저 증표를 소비한다. 뒤 단계에서 실패해도 같은 증표를 되살리지 않는다. */
    public void requireProofForSignup(String email, String proof) {
        if (!properties.enabled()) {
            return;
        }
        if (proof == null || !TOKEN.matcher(proof).matches()
            || !store.consume(Member.canonicalEmail(email), tokens.fingerprint(proof))) {
            throw new MemberException(MemberErrorCode.SIGNUP_EMAIL_PROOF_INVALID);
        }
    }

    private String admit(Operation operation, String email, String clientSubject) {
        if (!properties.enabled() || clientSubject == null || !CLIENT_SUBJECT.matcher(clientSubject).matches()) {
            throw new MemberException(MemberErrorCode.SIGNUP_EMAIL_VERIFICATION_UNAVAILABLE);
        }
        String canonicalEmail = Member.canonicalEmail(email);
        store.admit(operation, canonicalEmail, clientSubject).ifPresent(wait -> { throw limited(wait); });
        return canonicalEmail;
    }

    private static LoginAttemptLimitedException limited(Duration wait) {
        return new LoginAttemptLimitedException(MemberErrorCode.SIGN_UP_ATTEMPT_LIMITED, wait);
    }

    public record Delivery(String email, String issuance, String code) {

        @Override
        public String toString() {
            return "SignupEmailDelivery";
        }
    }
}
