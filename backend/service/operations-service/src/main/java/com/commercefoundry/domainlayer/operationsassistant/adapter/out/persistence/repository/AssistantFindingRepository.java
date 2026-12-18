package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity.AssistantFindingEntity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AssistantFindingRepository extends JpaRepository<AssistantFindingEntity, Long> {

    /** 그 종류 · 상태의 결과, 아이디 오름차순 (인덱스 {@code idx_assistant_finding_status_type_id} — 조건 두 칸 뒤 정렬 칸까지 인덱스 순서다). */
    List<AssistantFindingEntity> findByStatusAndTypeOrderByIdAsc(AssistantFinding.Status status, String type);

    /** 그 종류에서 주어진 원천 아이디의 결과 (유니크 {@code uk_assistant_finding_type_source_id}). */
    List<AssistantFindingEntity> findByTypeAndSourceIdIn(String type, Collection<Long> sourceIds);
}
