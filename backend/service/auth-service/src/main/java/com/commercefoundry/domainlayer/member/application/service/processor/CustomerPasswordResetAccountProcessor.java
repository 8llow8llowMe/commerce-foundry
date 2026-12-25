package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 고객 비밀번호 재설정의 회원 확인과 저장 (#1879). 활성 고객({@link Member#isActiveCustomer})만 대상이다 — 요청할 때와 쓸 때 모두 본다. */
@Component
@RequiredArgsConstructor
public class CustomerPasswordResetAccountProcessor {

    private final MemberRepositoryPort memberRepositoryPort;
    private final MemberSessionRevocationProcessor memberSessionRevocationProcessor;

    /** 링크를 받을 수 있는 고객. 미가입 · 운영자 · 탈퇴 회원은 빈 값이다. 소셜 가입 · 이관 회원도 활성 고객이면 받는다. */
    @Transactional(readOnly = true)
    public Optional<Member> findRecipient(String email) {
        return memberRepositoryPort.findByEmail(Member.normalizeEmail(email)).filter(Member::isActiveCustomer);
    }

    /**
     * 잠근 최신 행의 역할 · 비밀번호(링크를 만들 때 그대로인지)를 검사하고, 저장 · flush 뒤 그 고객의 refresh 토큰을 모두 폐기한다. 소셜 연결은 건드리지 않는다.
     *
     * <p>Redis 호출을 이 트랜잭션 안에 두는 명시적 보안 예외다(운영자 재설정과 같다, {@code security-guide.md} §11). 폐기가 실패하면 비밀번호도 롤백해
     * "비밀번호만 바뀌고 옛 세션이 남은" 성공을 만들지 않는다. 폐기 뒤 커밋이 실패하면 비밀번호는 그대로이고 기존 로그인만 끊긴다 — 되돌리지 않는다.
     *
     * <p>폐기 시각은 잠근 뒤에 잰다. 옛 비밀번호 로그인은 이 잠금 전에 재확인을 마쳤거나(로그인 시작 시각이 폐기 시각보다 이르다) 잠금 뒤에 바뀐 해시를 보고 실패한다
     * ({@code MemberLoginProcessor#revalidateCustomer}).
     *
     * <p>운영자 재설정과 달리 NOWAIT 가 아니라 트랜잭션 시간(5초)까지 기다리는 잠금이다 — 고객은 로그인 · 주소록 · 프로필 변경도 같은 행을 짧게 잠그므로,
     * 겹칠 때마다 거절하면 이미 소비한 링크만 잃는다.
     *
     * @throws MemberException {@link MemberErrorCode#CUSTOMER_PASSWORD_RESET_INVALID} — 회원 없음 · 활성 고객 아님 · 링크를 만든 뒤 비밀번호가 바뀜.
     *                         {@link MemberErrorCode#TOKEN_STORE_UNAVAILABLE} — 폐기 실패, 비밀번호는 롤백된다
     */
    @Transactional(timeout = 5)
    public Member reset(CustomerPasswordResetGrant grant, String passwordHash) {
        Member customer = memberRepositoryPort.findByIdForUpdate(grant.memberId())
            .filter(Member::isActiveCustomer)
            .filter(grant::matches)
            .orElseThrow(() -> new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID));
        Member changed = memberRepositoryPort.save(customer.changePassword(passwordHash));
        memberSessionRevocationProcessor.revokeAll(changed.id());
        return changed;
    }
}
