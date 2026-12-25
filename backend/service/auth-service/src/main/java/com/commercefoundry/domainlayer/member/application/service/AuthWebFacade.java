package com.commercefoundry.domainlayer.member.application.service;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.AuthTokenResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.AuthWebPresenter;
import com.commercefoundry.domainlayer.member.application.command.LoginCommand;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.in.AuthWebUseCase;
import com.commercefoundry.domainlayer.member.application.service.processor.AuthTokenProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.LoginGuardProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberLoginProcessor;
import com.commercefoundry.domainlayer.member.domain.model.AttemptKind;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenSession;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionTimedOutException;

/**
 * 트랜잭션을 여기에 걸지 않는다 — 토큰 · 시도 계수 저장소(Redis)는 외부 I/O 이고 비밀번호 비교(BCrypt)는 의도적으로 느린 CPU 작업이다.
 * 트랜잭션 안에서 하면 그동안 DB 커넥션을 쥐고 있게 된다. DB 구간(회원 조회 · 잠금 재확인)만 {@link MemberLoginProcessor} 에서 짧게 건다
 * ({@code architecture-guide.md} §3 Facade).
 */
@Service
@RequiredArgsConstructor
public class AuthWebFacade implements AuthWebUseCase {

    private final MemberLoginProcessor memberLoginProcessor;
    private final LoginGuardProcessor loginGuardProcessor;
    private final AuthTokenProcessor authTokenProcessor;
    private final AuthWebPresenter authWebPresenter;
    private final Clock clock;

    /**
     * 정규화(한 번) → 시도 제한 → 조회(readOnly) → 비밀번호 비교(트랜잭션 밖) → 잠금 재확인 → 창 지우기 → refresh 저장 · access 발급
     * (#66 · #1879, {@code security-guide.md} §14).
     *
     * <ul>
     *   <li>시도 제한을 조회 · BCrypt 보다 먼저 본다 — 초과면 DB · BCrypt · 발급 없이 429 {@code AUTH_040} 이라, 있는 계정과 없는 계정이 같은 응답 · 같은 시간이다.</li>
     *   <li>계수기 장애(503 {@code AUTH_013})는 잡지 않는다(fail-closed) — BCrypt 도 돌지 않는다.</li>
     *   <li>정규화할 수 없는 이메일은 세지 않고 조회도 하지 않는다 — "없는 회원" 과 같은 더미 비교로 400 {@code AUTH_001} 이다. 어떤 계정과도 맞지 않는다.</li>
     *   <li>로그인 시각은 회원을 읽기 전에 잰다. 비교하는 동안 비밀번호 재설정이 끝나면 잠금 재확인이 거절하고, 재확인 뒤에 재설정이 끝나면 로그인 시각이
     *       폐기 시각보다 앞서 refresh 회전이 거절된다 — 옛 비밀번호로 시작한 로그인이 재설정 뒤까지 살아남지 않는다.</li>
     *   <li>재확인의 잠금 대기 초과도 {@code AUTH_001} 이다 — 다른 응답을 주면 비밀번호가 맞았다는 사실이 드러난다(관리자 로그인과 같다).</li>
     *   <li>창은 인증에 성공했을 때만 지운다(best-effort). 인증에 성공했으면 이메일은 언제나 있다.</li>
     * </ul>
     */
    @Override
    public AuthTokenResponse login(LoginCommand command) {
        Instant loginStartedAt = clock.instant();
        Optional<String> email = memberLoginProcessor.normalizeEmail(command.email());
        email.ifPresent(normalized -> loginGuardProcessor.admit(AttemptKind.LOGIN, normalized));
        Optional<Member> candidate = email.flatMap(memberLoginProcessor::findByEmail);
        Member member = revalidate(memberLoginProcessor.authenticate(candidate, command.rawPassword()));
        email.ifPresent(normalized -> loginGuardProcessor.clear(AttemptKind.LOGIN, normalized));
        return authWebPresenter.toTokenResponse(authTokenProcessor.issueForLogin(member, loginStartedAt));
    }

    private Member revalidate(Member authenticated) {
        try {
            return memberLoginProcessor.revalidateCustomer(authenticated);
        } catch (QueryTimeoutException | TransactionTimedOutException | PessimisticLockingFailureException contention) {
            throw new MemberException(MemberErrorCode.LOGIN_FAILED, contention);
        }
    }

    /**
     * 세션 읽기 → 회원 조회(역할) → 회전 → 발급 순서다. 회원 조회를 회전보다 먼저 한다 — 회전 뒤에 DB 가 실패하면
     * 옛 토큰은 회전됐는데 새 토큰은 받지 못한 상태가 남는다(유예가 지나면 재시도가 재사용 감지로 끝난다).
     */
    @Override
    public AuthTokenResponse reissue(String refreshToken) {
        RefreshTokenSession session = authTokenProcessor.findSession(refreshToken);
        Member customer = memberLoginProcessor.findCustomer(session.memberId()).orElse(null);
        return authWebPresenter.toTokenResponse(authTokenProcessor.reissue(session, customer));
    }

    @Override
    public void logout(long memberId, String tokenId, String refreshToken) {
        authTokenProcessor.logout(memberId, tokenId, refreshToken);
    }
}
