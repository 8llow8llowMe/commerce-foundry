package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.AccessTokenRevocationPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberWithdrawnEventPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원 탈퇴(#884)가 member 컨텍스트에서 읽고 쓰는 일. withdrawal 컨텍스트의 Facade 만 부른다 ({@code architecture-guide.md} §3 컨텍스트 간 의존 — Processor 만 Facade 에서).
 *
 * <p>탈퇴는 {@link #lockForWithdrawal} → 다른 컨텍스트의 삭제(배송지) → {@link #withdraw} 를 Facade 가 연 한 트랜잭션에서 부르고, 커밋한 뒤 {@link #endCurrentSession} 을 부른다.
 * 본인 재확인은 그 전에 트랜잭션 밖에서 끝낸다({@link MemberWithdrawalReconfirmationProcessor}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MemberWithdrawalProcessor {

    private final MemberRepositoryPort memberRepositoryPort;
    private final SocialIdentityRepositoryPort socialIdentityRepositoryPort;
    private final MemberWithdrawnEventPort memberWithdrawnEventPort;
    private final MemberSessionRevocationProcessor memberSessionRevocationProcessor;
    private final AuthTokenProcessor authTokenProcessor;
    private final AccessTokenRevocationPort accessTokenRevocationPort;
    private final Clock clock;

    /**
     * 탈퇴할 수 있는 회원(활성 고객)인지 확인하고, 연결된 간편 로그인 제공자를 제공자 선언 순서로 돌려준다.
     *
     * <p>짧은 읽기 트랜잭션 하나로 끝낸다 — 호출한 Facade 는 이 뒤에 order-service 원격 호출을 하므로 트랜잭션을 걸지 않는다.
     * 없는 회원 · 탈퇴 회원 · 운영자는 모두 같은 404 · AUTH_003 이다(탈퇴 여부 · 계정 종류를 따로 드러내지 않는다).
     *
     * @throws MemberException {@link MemberErrorCode#NOT_FOUND_MEMBER} — 회원이 없거나 활성 고객이 아니다
     */
    @Transactional(readOnly = true)
    public List<SocialProvider> getActiveCustomerSocialProviders(long memberId) {
        memberRepositoryPort.findById(memberId).filter(Member::isActiveCustomer).orElseThrow(() -> new MemberException(MemberErrorCode.NOT_FOUND_MEMBER));
        return socialIdentityRepositoryPort.findProviders(memberId).stream().distinct().sorted().toList();
    }

    /**
     * 회원 행을 잠그고, 재확인한 뒤로 바뀐 것이 없는지 본다. 잠금은 트랜잭션이 끝날 때 풀린다. 다른 행보다 먼저 잠근다({@code security-guide.md} §13).
     *
     * <p>폐기 시각을 잠근 뒤에 읽어야 먼저 끝난 비밀번호 재설정 · 연결 해제가 반드시 보인다. 그래서 이 Redis 읽기는 트랜잭션 안에 둔다(연결 · 해제와 같은 보안 예외).
     * 해시보다 먼저 본다 — 재설정과 겹쳤으면 비밀번호가 틀린 것이 아니라 다시 로그인하는 것이 맞다.
     *
     * @param confirmed {@link MemberWithdrawalReconfirmationProcessor#reconfirm} 이 돌려준 회원
     * @return 잠근 최신 회원 — {@link #withdraw} 에 그대로 넘긴다
     * @throws MemberException {@link MemberErrorCode#NOT_FOUND_MEMBER} — 회원이 없거나 활성 고객이 아니다(겹친 탈퇴가 먼저 끝난 경우 포함).
     *                         {@link MemberErrorCode#MEMBER_UPDATE_CONFLICT} — 계정 종류가 바뀌었다. {@link MemberErrorCode#REFRESH_TOKEN_INVALID} — 폐기 전 access 다.
     *                         {@link MemberErrorCode#SOCIAL_REAUTH_FAILED} — 확인한 뒤 비밀번호가 바뀌었다. {@link MemberErrorCode#TOKEN_STORE_UNAVAILABLE} — 폐기 시각을 읽지 못했다
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Member lockForWithdrawal(Member confirmed, Instant accessIssuedAt) {
        Member locked = memberRepositoryPort.findByIdForUpdate(confirmed.id()).filter(Member::isActiveCustomer)
            .orElseThrow(() -> new MemberException(MemberErrorCode.NOT_FOUND_MEMBER));
        if (locked.isSocialOnly() != confirmed.isSocialOnly()) {
            throw new MemberException(MemberErrorCode.MEMBER_UPDATE_CONFLICT);
        }
        memberSessionRevocationProcessor.requireIssuedAfterRevocation(locked.id(), accessIssuedAt);
        if (!locked.passwordHash().equals(confirmed.passwordHash())) {
            throw new MemberException(MemberErrorCode.SOCIAL_REAUTH_FAILED);
        }
        return locked;
    }

    /**
     * 회원 행을 익명화하고, 탈퇴 이벤트를 outbox 에 남기고, 간편 로그인 연결을 모두 지우고, 모든 기기의 refresh 를 폐기한다. 동의 이력은 그대로 둔다.
     *
     * <p>폐기는 트랜잭션 안의 <b>마지막</b>이다(보안 예외, {@code security-guide.md} §13). 폐기가 실패하면 탈퇴도 롤백하고, 뒤에 SQL 이 남으면 Redis 지연으로 시간 상한을 넘겨
     * 폐기만 되고 탈퇴는 롤백될 수 있다. outbox INSERT 는 저장할 때 나가지 않으므로 <b>연결 삭제보다 먼저</b> 남긴다 — 그 삭제가 쌓인 쓰기를 모두 flush 한다.
     * 순서를 바꾸면 outbox INSERT 가 커밋할 때, 곧 폐기 뒤에 나간다.
     *
     * @param locked 같은 트랜잭션에서 {@link #lockForWithdrawal} 이 돌려준 회원
     * @return 탈퇴 시각. 회원 행 · 이벤트에 남긴 값과 같다
     * @throws MemberException {@link MemberErrorCode#TOKEN_STORE_UNAVAILABLE} — 폐기하지 못했다. 회원은 그대로이고 로그인만 끊겼을 수 있다
     * @throws IllegalStateException 이메일 묘비값을 다른 회원이 이미 쓰고 있다 — 신규 계정은 그 도메인을 받지 않으므로 이관 · 수동 SQL 로 들어온 행이다
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Instant withdraw(Member locked) {
        Member withdrawn = anonymize(locked);
        memberWithdrawnEventPort.withdrawn(withdrawn.id(), withdrawn.withdrawnAt());
        socialIdentityRepositoryPort.deleteAllByMemberId(withdrawn.id());
        memberSessionRevocationProcessor.revokeAll(withdrawn.id());
        return withdrawn.withdrawnAt();
    }

    /** 시각은 DB 칸의 정밀도(마이크로초)로 맞춘다 — 회원 행 · 이벤트 · 응답이 같은 값이 되게. */
    private Member anonymize(Member locked) {
        try {
            return memberRepositoryPort.save(locked.withdraw(clock.instant().truncatedTo(ChronoUnit.MICROS)));
        } catch (MemberException exception) {
            if (exception.getErrorCode() != MemberErrorCode.DUPLICATE_EMAIL) {
                throw exception;
            }
            // "이미 가입된 이메일"(AUTH_002)로 답하면 고객이 고칠 수 있는 오류로 보인다. 데이터를 고쳐야 하는 일이라 500 으로 올린다.
            // MemberException 을 원인으로 달지 않는다 — Spring 은 원인 예외로도 핸들러를 골라 409 AUTH_002 로 답한다
            log.error("member withdrawal failed, tombstone email already taken: memberId={}", locked.id());
            throw new IllegalStateException("탈퇴 회원의 이메일 묘비값을 다른 회원이 쓰고 있다", exception.getCause());
        }
    }

    /**
     * 커밋한 뒤 지금 기기의 access 와 refresh family 를 정리한다. 탈퇴는 이미 끝나 되돌릴 수 없으므로 실패해도 던지지 않고 warn 만 남긴다.
     *
     * <p>access 차단을 먼저 한다 — refresh 는 폐기 시각이 이미 막고 있고, access 는 이 차단이 없으면 만료까지 다른 서비스에서 유효하다. 하나가 실패해도 다른 하나는 시도한다.
     *
     * @param tokenId 이 요청의 access 토큰 {@code jti}
     * @param refreshToken 없거나 모양이 다르거나 남의 토큰이면 건드리지 않는다
     */
    public void endCurrentSession(long memberId, String tokenId, String refreshToken) {
        attempt("access token revocation", memberId, tokenId, () -> accessTokenRevocationPort.revoke(tokenId));
        attempt("refresh family revocation", memberId, tokenId, () -> authTokenProcessor.revokeOwnFamily(memberId, refreshToken));
    }

    private static void attempt(String step, long memberId, String tokenId, Runnable command) {
        try {
            command.run();
        } catch (RuntimeException exception) {
            log.warn("session cleanup after withdrawal failed: step={}, memberId={}, jti={}, cause={}", step, memberId, tokenId, exception.getClass().getSimpleName());
        }
    }
}
