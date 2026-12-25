package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.LoginAttemptLimitedException;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.info.CustomerPasswordResetRecipient;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetMailPort;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetStorePort;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetAttempt;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.LoginAttemptOutcome;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenFormat;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 고객 비밀번호 재설정 링크의 시도 제한 · 발급 · 소비 (#1879). DB 를 쓰지 않는다 — 회원 확인과 비밀번호 저장은 {@link CustomerPasswordResetAccountProcessor} 다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class CustomerPasswordResetProcessor {

    /** 클라이언트 주체 누락 warn 사이의 최소 간격. */
    static final Duration MISSING_SUBJECT_WARN_INTERVAL = Duration.ofMinutes(1);

    private static final String CLIENT_SUBJECT = "[A-Za-z0-9_-]{22}";

    private final CustomerPasswordResetStorePort storePort;
    private final CustomerPasswordResetMailPort mailPort;
    private final CustomerPasswordResetProperties properties;
    private final OpaqueTokenGenerator opaqueTokenGenerator;
    private final Clock clock;

    private final AtomicLong nextMissingSubjectWarnAtMillis = new AtomicLong(Long.MIN_VALUE);

    /**
     * 링크 요청을 센다. 회원을 조회하기 전이라 429 는 가입 여부와 무관하다. 세 한도가 모두 남았을 때만 함께 센다 — 하나라도 차면 나머지는 줄지 않는다.
     *
     * @param clientSubject 게이트웨이가 넣은 값. 없거나 형식이 다르면 클라이언트 차원만 건너뛰고 warn 을 남긴다({@code security-guide.md} §7-3)
     */
    public void admitRequest(String email, String clientSubject) {
        requireEnabled();
        storePort.admitRequest(email, usableSubject(clientSubject)).ifPresent(retryAfter -> {
            throw new LoginAttemptLimitedException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_LIMITED, retryAfter);
        });
    }

    /** 센 뒤에 접수하지 못한 요청의 이메일 1회를 되돌린다. best-effort — 저장소 장애여도 응답을 바꾸지 않는다. 남은 1회는 창과 함께 끝난다. */
    public void releaseRequestEmail(String email) {
        try {
            storePort.releaseRequestEmail(email);
        } catch (MemberException failure) {
            log.warn("customer password reset email attempt not released: code={}", failure.getErrorCode().getCode());
        }
    }

    /**
     * 256비트 난수 링크를 만들어 저장된 회원 이메일로 보낸다. 요청으로 받은 이메일로는 보내지 않는다. 발송이 실패하면 링크를 폐기한다 —
     * 폐기까지 실패하면 권한이 유효 시간까지 남을 수 있다.
     */
    public void send(Member customer) {
        String token = opaqueTokenGenerator.generate();
        String fingerprint = opaqueTokenGenerator.fingerprint(token);
        storePort.save(fingerprint, CustomerPasswordResetGrant.of(customer), properties.tokenTtl());
        try {
            mailPort.send(customer.email(), properties.resetUrl() + "#token=" + token, properties.tokenTtl());
        } catch (RuntimeException failure) {
            storePort.discard(fingerprint);
            throw failure;
        }
    }

    /** 소셜 전용 계정에 링크 대신 간편 로그인 안내를 보낸다 (#1894). 토큰을 만들지 않아 실패해도 폐기할 것이 없다. */
    public void sendSocialLoginNotice(CustomerPasswordResetRecipient recipient) {
        mailPort.sendSocialLoginNotice(recipient.customer().email(), recipient.socialProviders());
    }

    /**
     * 링크를 소비한다. 모양이 틀린 토큰은 저장소를 부르지 않는다. 이 메서드를 지난 요청만 BCrypt 를 실행한다 — 링크 하나당 한 번이다.
     *
     * @throws MemberException {@link MemberErrorCode#CUSTOMER_PASSWORD_RESET_INVALID} — 위조 · 만료 · 재사용 · 운영자 링크. 어느 쪽인지 밝히지 않는다
     */
    public CustomerPasswordResetGrant consume(String token, String clientSubject) {
        requireEnabled();
        String subject = usableSubject(clientSubject);
        if (subject != null) {
            admitUse(subject);
        }
        // refresh 토큰과 같은 생성기(OpaqueTokenGenerator)라 모양 규칙도 같다
        if (!RefreshTokenFormat.isWellFormed(token)) {
            throw new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID);
        }
        return storePort.consume(opaqueTokenGenerator.fingerprint(token))
            .orElseThrow(() -> new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID));
    }

    private void admitUse(String subject) {
        LoginAttemptOutcome outcome = storePort.recordUse(subject);
        if (outcome.exceeds(CustomerPasswordResetAttempt.USE_CLIENT.maxAttempts())) {
            throw new LoginAttemptLimitedException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_LIMITED, outcome.retryAfter());
        }
    }

    private void requireEnabled() {
        if (!properties.enabled()) {
            throw new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);
        }
    }

    /**
     * 쓸 수 있는 클라이언트 주체 또는 null. 없으면 클라이언트 한도가 걸리지 않는 상태라 운영자가 알아야 한다 — 게이트웨이 설정이 빠졌거나 게이트웨이를 거치지 않은 요청이다.
     * 받은 값은 남기지 않는다. 익명 요청이 로그를 채우지 못하게 간격당 한 번만 남긴다.
     */
    private String usableSubject(String value) {
        if (value != null && value.matches(CLIENT_SUBJECT)) {
            return value;
        }
        long now = clock.millis();
        long next = nextMissingSubjectWarnAtMillis.get();
        if (now >= next && nextMissingSubjectWarnAtMillis.compareAndSet(next, now + MISSING_SUBJECT_WARN_INTERVAL.toMillis())) {
            log.warn("customer password reset client limit is off: X-Client-Subject is {} (logged at most once per minute)", value == null ? "missing" : "malformed");
        }
        return null;
    }
}
