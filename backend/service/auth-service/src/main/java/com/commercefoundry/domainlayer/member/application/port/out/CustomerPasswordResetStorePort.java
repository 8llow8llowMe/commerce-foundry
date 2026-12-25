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
     * 링크 요청의 세 한도(클라이언트 · 이메일 · 전체, {@link CustomerPasswordResetAttempt})를 한 번에 확인하고 <b>모두 남았을 때만 함께</b> 1회씩 더한다.
     * 하나라도 찼으면 아무것도 더하지 않는다 — 전체 한도에 걸려 메일을 받지 못한 고객의 이메일 한도까지 줄지 않게.
     *
     * @param email         구현이 정규화한 뒤 HMAC 으로만 키에 넣는다
     * @param clientSubject {@code X-Client-Subject}. {@code null} 이면 클라이언트 한도를 보지 않는다
     * @return 통과했으면 빈 값, 막혔으면 다시 허용될 때까지 남은 시간(찬 한도가 여럿이면 가장 긴 것)
     */
    Optional<Duration> admitRequest(String email, String clientSubject);

    /** {@link #admitRequest} 가 더한 이메일 1회를 되돌린다. 창의 남은 시간은 그대로다. 창이 이미 끝났으면 아무 일도 없다. */
    void releaseRequestEmail(String email);

    /** 링크 사용 1회를 클라이언트 한도에 더하고 창 안의 시도 수와 남은 시간을 돌려준다. 한도 판정은 부르는 쪽이 한다. */
    LoginAttemptOutcome recordUse(String clientSubject);
}
