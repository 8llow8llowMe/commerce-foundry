package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원 탈퇴(#884)가 member 컨텍스트에서 읽는 사실. withdrawal 컨텍스트의 Facade 만 부른다 ({@code architecture-guide.md} §3 컨텍스트 간 의존 — Processor 만 Facade 에서).
 */
@Component
@RequiredArgsConstructor
public class MemberWithdrawalProcessor {

    private final MemberRepositoryPort memberRepositoryPort;
    private final SocialIdentityRepositoryPort socialIdentityRepositoryPort;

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
}
