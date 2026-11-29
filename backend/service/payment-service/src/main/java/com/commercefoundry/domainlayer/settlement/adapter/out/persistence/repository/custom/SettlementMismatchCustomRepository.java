package com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.custom;

import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchSearchCriteria;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementMismatchAdminQueryResult;
import org.springframework.data.domain.Page;

public interface SettlementMismatchCustomRepository {

    /** 상태 · 종류 · 매출일 범위(모두 선택, AND)로 거른 불일치 한 페이지 — 발견 시각 내림차순, 같으면 아이디 내림차순. */
    Page<SettlementMismatchAdminQueryResult> search(SettlementMismatchSearchCriteria criteria);
}
