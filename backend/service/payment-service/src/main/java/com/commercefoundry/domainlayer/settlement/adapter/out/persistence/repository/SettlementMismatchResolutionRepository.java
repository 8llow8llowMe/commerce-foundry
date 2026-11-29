package com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.SettlementMismatchResolutionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

/** 정산 불일치 수동 해소 이력 (#219 PR3b) — 쓰기(append)만 한다. 조회 API 는 후속이라 파생 쿼리도 아직 없다. */
public interface SettlementMismatchResolutionRepository extends JpaRepository<SettlementMismatchResolutionEntity, Long> {
}
