package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.port.out.MarketingConsentEventPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberAgreementRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.MarketingConsentSource;
import com.commercefoundry.domainlayer.member.domain.model.MemberAgreement;
import com.commercefoundry.domainlayer.member.domain.model.SocialProfile;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SignUpAgreements;
import com.commercefoundry.global.properties.AgreementProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class SocialMemberProcessor {
    private final SocialIdentityRepositoryPort identityRepository;
    private final MemberRepositoryPort memberRepository;
    private final MemberAgreementRepositoryPort agreementsRepository;
    private final AgreementProperties agreementProperties;
    private final SnowflakeIdGenerator ids;
    private final PasswordEncoder passwordEncoder;
    private final MarketingConsentEventPort marketingConsentEvents;

    /**
     * 연결된 회원. 연결이 없으면 빈 값(새 가입으로 간다).
     *
     * <p>연결이 탈퇴 회원(#884)을 가리키면 그 회원으로 로그인시키지 않는다. 탈퇴 처리는 소셜 연결을 같은 트랜잭션에서 지우므로 정상이면 "연결 없음 → 새 가입" 이고,
     * 여기는 연결이 남은 경우의 방어다 — 관리자 계정을 가리킬 때와 같은 {@code AUTH_001} 로 끝내고 연결을 고치지 않는다(조회 트랜잭션).
     *
     * @throws MemberException {@link MemberErrorCode#LOGIN_FAILED} — 연결된 회원이 없거나 · 고객이 아니거나 · 탈퇴했다
     */
    @Transactional(readOnly = true)
    public Optional<Member> find(SocialProfile profile) {
        return identityRepository.findMemberId(profile.provider(), profile.subject()).map(id ->
            memberRepository.findById(id).filter(Member::isActiveCustomer)
                .orElseThrow(() -> new MemberException(MemberErrorCode.LOGIN_FAILED)));
    }

    /** BCrypt는 DB 트랜잭션 밖이다. 랜덤 비밀번호 원문은 반환하거나 저장하지 않는다. */
    public String hashRandomPassword() {
        return passwordEncoder.encode(SocialAuthorizationProcessor.randomToken());
    }

    /**
     * 외부 provider I/O와 BCrypt가 끝난 뒤 회원 · identity · 약관을 함께 저장한다.
     * 제공자 이메일이 묘비값 도메인(#884, {@link Member#isReservedEmail})이면 쓸 수 있는 이메일이 없는 것과 같이 {@code AUTH_055} 다.
     */
    @Transactional
    public Member register(SocialProfile profile, SignUpAgreements agreements, String passwordHash) {
        if (agreements == null) {
            throw new MemberException(MemberErrorCode.SOCIAL_AGREEMENTS_REQUIRED);
        }
        if (!profile.usableEmail() || profile.email() == null || profile.email().isBlank()) {
            throw new MemberException(MemberErrorCode.SOCIAL_EMAIL_REQUIRED);
        }
        String email;
        try {
            email = Member.normalizeEmail(profile.email());
            if (!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") || Member.isReservedEmail(email)) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException invalid) {
            throw new MemberException(MemberErrorCode.SOCIAL_EMAIL_REQUIRED);
        }
        if (memberRepository.existsByEmail(email)) {
            throw new MemberException(MemberErrorCode.DUPLICATE_EMAIL);
        }
        String name = profile.name();
        if (name == null || name.isBlank()) {
            name = "소셜 회원";
        }
        name = name.strip();
        if (name.length() > Member.NAME_MAX_LENGTH) {
            name = name.substring(0, Character.isHighSurrogate(name.charAt(Member.NAME_MAX_LENGTH - 1)) ? Member.NAME_MAX_LENGTH - 1 : Member.NAME_MAX_LENGTH);
        }
        Member member = memberRepository.save(Member.signUp(ids.generateId(), email, passwordHash, name, null));
        identityRepository.append(ids.generateId(), member.id(), profile.provider(), profile.subject());
        AgreementProperties.Versions versions = agreementProperties.versions();
        List<MemberAgreement> history = agreements.toHistory(member.id(), ids::generateId, type -> switch (type) {
            case TERMS_OF_SERVICE -> versions.termsOfService();
            case PRIVACY_POLICY -> versions.privacyPolicy();
            case MARKETING, MARKETING_NIGHT -> versions.marketing();
        });
        agreementsRepository.appendAll(history);
        // 가입 때의 광고성 정보 동의 · 거부도 처리 결과 통지 대상이다(#230 C3a) — 같은 트랜잭션의 outbox 에 남긴다
        marketingConsentEvents.changed(history, MarketingConsentSource.SOCIAL_SIGN_UP);
        return member;
    }
}