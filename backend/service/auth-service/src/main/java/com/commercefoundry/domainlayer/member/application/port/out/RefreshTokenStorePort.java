package com.commercefoundry.domainlayer.member.application.port.out;

import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationResult;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenSession;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * refresh 토큰 저장 · 회전 · 폐기 ({@code security-guide.md} §2-3). 토큰 원문이 아니라 지문만 넘긴다.
 *
 * <p>모든 메서드는 저장소에 닿지 못하면 {@link MemberException}({@code TOKEN_STORE_UNAVAILABLE}, 503)을 던진다.
 * TTL · 유예 같은 정책 값은 부르는 쪽이 정해 넘긴다 — 저장소는 기록과 원자 판정만 한다.
 */
public interface RefreshTokenStorePort {

    /**
     * 로그인 — 새 family 와 그 첫 토큰을 함께(원자) 둘 다 {@code ttl} 로 저장한다. family 에는 {@code loginAt} 을 남긴다 — 절대 수명을 재는 기준이고 회전해도 바뀌지 않는다.
     * {@code ttl} ≤ family 절대 수명이 전제다({@link RefreshTokenRotationPolicy} 가 보장한다) — 그래서 로그인 시점에는 TTL 을 줄이지 않는다.
     */
    void saveNewFamily(String fingerprint, long memberId, String familyId, Instant loginAt, Duration ttl);

    /** 토큰과 그 family 가 둘 다 살아 있으면 세션, 아니면 빈 값. 읽기만 한다 — 판정은 {@link #rotate} 가 다시 한다. */
    Optional<RefreshTokenSession> findSession(String fingerprint);

    /**
     * 세션이 속한 family 의 최초 로그인 시각 — 회전해도 바뀌지 않는다. 탈퇴(#884)가 소셜 전용 회원의 최근 로그인을 확인할 때 쓴다.
     * 읽기만 한다. 회전도 재사용 감지도 하지 않아 family 를 지우지 않는다.
     *
     * <p>토큰이 이미 회전했거나, 저장된 주인 · family 가 세션과 다르거나, family 가 없거나, 저장된 시각이 손상됐으면 빈 값이다.
     * 얼마나 오래됐는지 · 미래인지 · 회원 전체 폐기 전인지는 부르는 쪽이 판정한다.
     */
    Optional<Instant> findLoginAt(RefreshTokenSession session);

    /**
     * 읽은 세션을 원자적으로 다시 확인하고 회전한다. 성공(회전 · 유예 안 형제 발급)이면 새 토큰을 같은 family 로 저장하고 family TTL 도 다시 건다 —
     * TTL 은 {@code min(정책 TTL, family 상한까지 남은 시간)} 이고 결과에 담는다. family 가 절대 수명을 다 썼거나 · family 값(로그인 시각)이 손상됐거나
     * (지금 + {@link RefreshTokenRotationPolicy#CLOCK_SKEW} 보다 미래 포함) · 유예 밖 재사용 · 형제 상한 초과면 family 를 지운다.
     *
     * @param now 회전 시각 — 유예 · 절대 수명 판정의 기준이다
     */
    RefreshTokenRotationResult rotate(RefreshTokenSession session, String newFingerprint, Instant now, RefreshTokenRotationPolicy policy);

    /** family 를 지운다 — 그 family 의 토큰이 모두 무효가 된다. 이미 없으면 아무 일도 없다. */
    void revokeFamily(String familyId);

    /**
     * 회원의 family 를 모두 폐기한다 (#1879 비밀번호 재설정 · #1895 소셜 연결 해제 · #884 탈퇴) — 로그인 시각이 {@code revokedAt} 이하인 family 는 다음 {@link #rotate} 에서 {@code MEMBER_REVOKED} 로 거절하고 지운다.
     * 회원별 family 목록을 두지 않으므로 기준 시각 하나로 끊는다 — 이 기능 전에 만든 family 도 함께 끊긴다. 더 늦은 기준이 이미 있으면 그대로 둔다.
     *
     * @param ttl 기준 시각을 남길 기간 — 폐기한 family 가 모두 사라질 때까지여야 한다
     */
    void revokeMemberFamilies(long memberId, Instant revokedAt, Duration ttl);

    /**
     * {@link #revokeMemberFamilies} 가 남긴 시각. 폐기한 적이 없거나 보관 기간이 지났으면 빈 값이다. 저장된 값이 손상됐으면 빈 값이 아니라 저장소 장애
     * ({@code TOKEN_STORE_UNAVAILABLE})로 던진다 — 언제 폐기했는지 모르는 회원을 통과시키지 않게.
     */
    Optional<Instant> findMemberRevokedAt(long memberId);
}
