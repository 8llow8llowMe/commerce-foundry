package com.commercefoundry.domainlayer.settlement.application.port.out;

import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchSearchCriteria;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementDayAdminQueryResult;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementMismatchAdminQueryResult;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.domain.Page;

/** 어드민의 읽기 전용 정산 조회 (#219 PR3a). 저장 · PG 조회 책임은 없다 — 수집 · 대사 쓰기는 {@code Settlement*RepositoryPort} 가 한다. */
public interface SettlementAdminQueryPort {

    /**
     * 기간 안의 매출일 요약과 수집 성공일의 지급 예정일 관측을 매출일 내림차순으로 읽는다.
     * 행이 없는 날짜는 결과에 없다. 한 통화 · 기간 상한(92일) 안이라 페이지가 없다. 호출자가 두 조회를 같은 읽기 스냅숏으로 묶는다.
     */
    List<SettlementDayAdminQueryResult> findDays(LocalDate from, LocalDate to, CurrencyCode currency);

    /** 불일치를 발견 시각 내림차순(같으면 아이디 내림차순)으로 한 페이지 읽는다. 전체 건수는 같은 조건이다. */
    Page<SettlementMismatchAdminQueryResult> searchMismatches(SettlementMismatchSearchCriteria criteria);
}
