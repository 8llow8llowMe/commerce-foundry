package com.commercefoundry.domainlayer.member.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.member.adapter.out.persistence.entity.MemberAgreementEntity;
import com.commercefoundry.domainlayer.member.domain.model.AgreementType;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MemberAgreementRepository extends JpaRepository<MemberAgreementEntity, Long> {

    /** 그 회원 · 유형의 가장 최근 행. {@code idx_member_agreement_member_id_agreement_type} 로 거른 뒤 정렬한다 — 회원 · 유형당 행은 몇 줄뿐이다. */
    Optional<MemberAgreementEntity> findFirstByMemberIdAndAgreementTypeOrderByCreatedAtDescIdDesc(Long memberId, AgreementType agreementType);

    /**
     * 유형별 최신 이력이 동의인 (회원, 유형) — 최신 이력이 철회라면 과거의 true 행도 반환하지 않는다. 회원별 조회 없이 한 문장의 스냅숏으로 판정한다
     * (#230 — C2 부터 마케팅 · 야간 두 유형을 같은 문장에서 읽는다). 탈퇴 회원(#884)은 철회 이력 없이 회원 상태로 뺀다.
     */
    @Query("""
        select a.memberId as memberId, a.agreementType as agreementType from MemberAgreementEntity a, MemberEntity m
        where m.id = a.memberId and m.role = :role and m.deactivatedAt is null and m.withdrawnAt is null
          and a.memberId in :memberIds and a.agreementType in :agreementTypes and a.agreed = true
          and not exists (
            select newer.id from MemberAgreementEntity newer
            where newer.memberId = a.memberId and newer.agreementType = a.agreementType
              and (newer.createdAt > a.createdAt or (newer.createdAt = a.createdAt and newer.id > a.id))
          )
        """)
    List<LatestAgreed> findLatestAgreed(List<Long> memberIds, List<AgreementType> agreementTypes, MemberRole role);

    /**
     * 수신 동의 재확인 대상 (#230 C2) — 유형의 최신 이력이 동의이고 그 동의가 {@code agreedBefore} 보다 이른 활성 고객. 회원 아이디 오름차순 커서다.
     * 마케팅 재확인 응답은 같은 유형의 동의 행이므로 최신 시각에 포함된다. 회원 아이디 · 최신 이력 시각만 읽는다(연락처 · 이름 없음).
     * 탈퇴 회원(#884)은 대상이 아니다.
     */
    @Query("""
        select a.memberId as memberId, a.createdAt as agreedAt from MemberAgreementEntity a, MemberEntity m
        where m.id = a.memberId and m.role = :role and m.deactivatedAt is null and m.withdrawnAt is null
          and a.agreementType = :agreementType and a.agreed = true and a.createdAt < :agreedBefore and a.memberId > :afterMemberId
          and not exists (
            select newer.id from MemberAgreementEntity newer
            where newer.memberId = a.memberId and newer.agreementType = a.agreementType
              and (newer.createdAt > a.createdAt or (newer.createdAt = a.createdAt and newer.id > a.id))
          )
        order by a.memberId
        """)
    List<AgreedSince> findAgreedBefore(AgreementType agreementType, Instant agreedBefore, long afterMemberId, MemberRole role, Limit limit);

    interface LatestAgreed {
        Long getMemberId();

        AgreementType getAgreementType();
    }

    interface AgreedSince {
        Long getMemberId();

        Instant getAgreedAt();
    }
}
