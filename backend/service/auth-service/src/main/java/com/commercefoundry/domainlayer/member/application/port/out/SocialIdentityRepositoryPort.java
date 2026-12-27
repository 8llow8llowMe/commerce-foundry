package com.commercefoundry.domainlayer.member.application.port.out;

import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.util.Optional;

public interface SocialIdentityRepositoryPort {
    Optional<Long> findMemberId(SocialProvider provider, String subject);
    java.util.List<SocialProvider> findProviders(long memberId);
    Optional<String> findSubject(long memberId, SocialProvider provider);
    void append(long id, long memberId, SocialProvider provider, String subject);

    /**
     * 그 회원의 연결을 모두 지운다. 회원 행을 잠근 트랜잭션 안에서 부른다 — 연결 · 로그인 재확인과 같은 순서(회원 행 → 연결 행)라 교착하지 않는다 (#1894).
     * 아직 내보내지 않은 이 트랜잭션의 쓰기를 먼저 모두 DB 로 보낸 뒤 지운다 — 탈퇴(#884)가 이 뒤에 SQL 이 남지 않는 데 기댄다.
     *
     * @return 지운 연결 수
     */
    int deleteAllByMemberId(long memberId);

    /**
     * 그 회원의 한 제공자 연결만 지운다 (#1895). 잠금 규칙은 {@link #deleteAllByMemberId} 와 같다.
     *
     * @return 지운 연결 수 — 0 이면 연결돼 있지 않았다
     */
    int deleteByMemberIdAndProvider(long memberId, SocialProvider provider);
}