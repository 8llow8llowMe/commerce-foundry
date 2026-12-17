package com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity.MarketingDeliveryEntity;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MarketingDeliveryRepository extends JpaRepository<MarketingDeliveryEntity, Long> {

    Optional<MarketingDeliveryEntity> findByScenarioAndMemberIdAndSubjectKey(MarketingScenario scenario, long memberId, String subjectKey);

    /** 양수 회원 ID 전체를 음수 bigint 잠금 키로 쓰고, PostgreSQL 의 void 반환값은 문자열로 읽는다. */
    @Query("select cast(function('pg_advisory_xact_lock', -d.memberId) as String) from MarketingDeliveryEntity d where d.id = :deliveryId")
    List<String> lockMemberForFrequencyCap(long deliveryId);

    /** 회원별 발송 빈도 제한 집계 (#230) — {@code idx_marketing_delivery_member_id_finished_at} 을 탄다. */
    long countByMemberIdAndStatusInAndFinishedAtGreaterThanEqual(long memberId, Collection<MarketingDeliveryStatus> statuses, Instant since);
}
