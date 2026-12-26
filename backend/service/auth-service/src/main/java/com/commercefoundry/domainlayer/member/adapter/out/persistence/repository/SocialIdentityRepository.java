package com.commercefoundry.domainlayer.member.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.member.adapter.out.persistence.entity.SocialIdentityEntity;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface SocialIdentityRepository extends JpaRepository<SocialIdentityEntity, Long> {
    @Query("select s.provider from SocialIdentityEntity s where s.memberId = :memberId order by s.provider")
    java.util.List<SocialProvider> findProvidersByMemberId(long memberId);
    Optional<SocialIdentityEntity> findByMemberIdAndProvider(long memberId, SocialProvider provider);
    Optional<SocialIdentityEntity> findByProviderAndSubject(SocialProvider provider, String subject);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SocialIdentityEntity s where s.memberId = :memberId")
    int deleteAllByMemberId(long memberId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SocialIdentityEntity s where s.memberId = :memberId and s.provider = :provider")
    int deleteByMemberIdAndProvider(long memberId, SocialProvider provider);
}