package com.commercefoundry.domainlayer.member.application.port.out;

import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetAttempt;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.LoginAttemptOutcome;
import java.time.Duration;
import java.util.Optional;

/**
 * 고객 비밀번호 재설정 링크의 권한과 시도 수 (#1879). 토큰 원문이 아니라 지문만 받는다. 운영자 링크 저장소({@link AdminPasswordResetTokenPort})와 키를 나눈다.
 * 모든 메서드는 저장소에 닿지 못하면 {@link MemberException}({@code TOKEN_STORE_UNAVAILABLE}, 503)을 던진다.
 */
public interface CustomerPasswordResetStorePort {

    void save(String fingerprint, CustomerPasswordResetGrant grant, Duration ttl);

    /** 읽기와 삭제를 한 번에 한다 — 같은 링크의 동시 요청 중 하나만 권한을 받는다. */
    Optional<CustomerPasswordResetGrant> consume(String fingerprint);

    void discard(String fingerprint);

    /**
     * 시도 1회를 더하고 창 안의 시도 수와 남은 시간을 돌려준다. 한도 판정은 부르는 쪽이 한다.
     *
     * @param subject 차원의 주체 — 이메일 차원은 이메일(구현이 정규화한 뒤 HMAC 으로만 키에 넣는다), 클라이언트 차원은 {@code X-Client-Subject}. 전체 차원은 보지 않는다
     */
    LoginAttemptOutcome record(CustomerPasswordResetAttempt attempt, String subject);
}
