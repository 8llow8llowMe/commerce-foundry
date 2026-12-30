package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Page;

/**
 * 어드민 탐지 결과 목록 읽기 (#224 P3-1). 쓰기 · 잠금은 {@link AssistantFindingRepositoryPort} 가 한다 — 이 포트는 잠그지 않고 읽기만 한다.
 */
public interface AssistantFindingQueryPort {

    /**
     * 그 상태이면서 주어진 종류에 드는 결과 한 페이지, 아이디 내림차순(행 생성순, 최근 생성 먼저 — 다시 열린 행은 원래 자리) 고정. 종류가 비면 DB 를 읽지 않고 빈 페이지다.
     * 조건 밖 종류의 행(다른 버전이 남긴 모르는 종류 포함)은 읽지 않는다.
     */
    Page<AssistantFinding> findPage(AssistantFinding.Status status, Set<AssistantFindingType> types, int page, int size);

    /** 그 종류에서 지금 {@code OPEN} 인 결과의 심각도별 건수. 원천 아이디 같은 행 값은 읽지 않는다. 없으면 모두 0 이다. */
    AssistantFindingOpenCounts countOpen(AssistantFindingType type);

    /** 그 종류의 스캔 상태. 아직 한 번도 스캔하지 않았으면 비어 있다. */
    Optional<AssistantFindingScan> findScan(AssistantFindingType type);
}
