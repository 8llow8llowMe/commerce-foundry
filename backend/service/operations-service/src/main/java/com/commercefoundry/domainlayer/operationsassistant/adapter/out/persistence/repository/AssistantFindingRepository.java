package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity.AssistantFindingEntity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface AssistantFindingRepository extends JpaRepository<AssistantFindingEntity, Long> {

    /** 그 종류 · 상태의 결과, 아이디 오름차순 (인덱스 {@code idx_assistant_finding_status_type_id} — 조건 두 칸 뒤 정렬 칸까지 인덱스 순서다). */
    List<AssistantFindingEntity> findByStatusAndTypeOrderByIdAsc(AssistantFinding.Status status, String type);

    /** 그 종류에서 주어진 원천 아이디의 결과 (유니크 {@code uk_assistant_finding_type_source_id}). */
    List<AssistantFindingEntity> findByTypeAndSourceIdIn(String type, Collection<Long> sourceIds);

    /**
     * 어드민 목록 (#224 P3-1) — 그 상태 · 주어진 종류의 결과, 아이디 내림차순 한 페이지와 자르기 전 총건수. 인덱스 {@code idx_assistant_finding_status_type_id} 의
     * 앞 두 칸(상태 · 종류)으로 거른다. 종류는 비어 있지 않아야 한다(호출자가 빈 집합이면 읽지 않는다).
     */
    Page<AssistantFindingEntity> findByStatusAndTypeInOrderByIdDesc(AssistantFinding.Status status, Collection<String> types, Pageable pageable);

    /** 그 종류 · 상태의 심각도별 건수. 심각도와 건수만 고른다 — 원천 아이디를 메모리에 올리지 않는다. 조건 두 칸은 위와 같은 인덱스의 앞 두 칸이다. */
    @Query("""
        select f.severity as severity, count(f.id) as findingCount
          from AssistantFindingEntity f
         where f.status = :status and f.type = :type
         group by f.severity
        """)
    List<SeverityCount> countBySeverity(AssistantFinding.Status status, String type);

    interface SeverityCount {
        AssistantFinding.Severity getSeverity();

        long getFindingCount();
    }
}
