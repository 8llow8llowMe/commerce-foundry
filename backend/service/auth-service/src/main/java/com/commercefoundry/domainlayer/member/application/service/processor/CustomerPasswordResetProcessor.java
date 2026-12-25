package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.LoginAttemptLimitedException;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetMailPort;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetStorePort;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetAttempt;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.LoginAttemptOutcome;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenFormat;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 고객 비밀번호 재설정 링크의 시도 제한 · 발급 · 소비 (#1879). DB 를 쓰지 않는다 — 회원 확인과 비밀번호 저장은 {@link CustomerPasswordResetAccountProcessor} 다. */
@Component
@RequiredArgsConstructor
public class CustomerPasswordResetProcessor {

    private static final String CLIENT_SUBJECT = "[A-Za-z0-9_-]{22}";

    private final CustomerPasswordResetStorePort storePort;
    private final CustomerPasswordResetMailPort mailPort;
    private final CustomerPasswordResetProperties properties;
    private final OpaqueTokenGenerator opaqueTokenGenerator;

    /**
     * 링크 요청을 센다. 회원을 조회하기 전이라 429 는 가입 여부와 무관하다. 좁은 차원부터 센다 — 클라이언트 · 이메일 한도에 걸린 요청은 전체 창을 쓰지 않는다.
     *
     * @param clientSubject 게이트웨이가 넣은 값. 없거나 형식이 다르면 클라이언트 차원만 건너뛴다({@code security-guide.md} §7-3)
     */
    public void admitRequest(String email, String clientSubject) {
        requireEnabled();
        if (isClientSubject(clientSubject)) {
            admit(CustomerPasswordResetAttempt.REQUEST_CLIENT, clientSubject);
        }
        admit(CustomerPasswordResetAttempt.REQUEST_EMAIL, email);
        admit(CustomerPasswordResetAttempt.REQUEST_GLOBAL, null);
    }

    /**
     * 256비트 난수 링크를 만들어 저장된 회원 이메일로 보낸다. 요청으로 받은 이메일로는 보내지 않는다. 발송이 실패하면 링크를 폐기한다 —
     * 폐기까지 실패하면 권한이 유효 시간까지 남을 수 있다.
     */
    public void send(Member customer) {
        String token = opaqueTokenGenerator.generate();
        String fingerprint = opaqueTokenGenerator.fingerprint(token);
        storePort.save(fingerprint, new CustomerPasswordResetGrant(customer.id(), customer.version()), properties.tokenTtl());
        try {
            mailPort.send(customer.email(), properties.resetUrl() + "#token=" + token, properties.tokenTtl());
        } catch (RuntimeException failure) {
            storePort.discard(fingerprint);
            throw failure;
        }
    }

    /**
     * 링크를 소비한다. 모양이 틀린 토큰은 저장소를 부르지 않는다. 이 메서드를 지난 요청만 BCrypt 를 실행한다 — 링크 하나당 한 번이다.
     *
     * @throws MemberException {@link MemberErrorCode#CUSTOMER_PASSWORD_RESET_INVALID} — 위조 · 만료 · 재사용 · 운영자 링크. 어느 쪽인지 밝히지 않는다
     */
    public CustomerPasswordResetGrant consume(String token, String clientSubject) {
        requireEnabled();
        if (isClientSubject(clientSubject)) {
            admit(CustomerPasswordResetAttempt.USE_CLIENT, clientSubject);
        }
        // refresh 토큰과 같은 생성기(OpaqueTokenGenerator)라 모양 규칙도 같다
        if (!RefreshTokenFormat.isWellFormed(token)) {
            throw new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID);
        }
        return storePort.consume(opaqueTokenGenerator.fingerprint(token))
            .orElseThrow(() -> new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID));
    }

    private void admit(CustomerPasswordResetAttempt attempt, String subject) {
        LoginAttemptOutcome outcome = storePort.record(attempt, subject);
        if (outcome.exceeds(attempt.maxAttempts())) {
            throw new LoginAttemptLimitedException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_LIMITED, outcome.retryAfter());
        }
    }

    private void requireEnabled() {
        if (!properties.enabled()) {
            throw new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);
        }
    }

    private static boolean isClientSubject(String value) {
        return value != null && value.matches(CLIENT_SUBJECT);
    }
}
