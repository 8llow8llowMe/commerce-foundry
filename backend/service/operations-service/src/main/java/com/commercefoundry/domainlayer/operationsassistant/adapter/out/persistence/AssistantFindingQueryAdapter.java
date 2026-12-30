package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity.AssistantFindingEntity;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity.AssistantFindingScanEntity;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingRepository;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingRepository.SeverityCount;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingScanRepository;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingQueryPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AssistantFindingQueryAdapter implements AssistantFindingQueryPort {

    private final AssistantFindingRepository findings;
    private final AssistantFindingScanRepository scans;

    @Override
    public Page<AssistantFinding> findPage(AssistantFinding.Status status, Set<AssistantFindingType> types, int page, int size) {
        var pageable = PageRequest.of(page, size);
        if (types.isEmpty()) {
            return Page.empty(pageable);
        }
        var names = types.stream().map(AssistantFindingType::name).sorted().toList();
        return findings.findByStatusAndTypeInOrderByIdDesc(status, names, pageable).map(AssistantFindingEntity::toDomain);
    }

    @Override
    public AssistantFindingOpenCounts countOpen(AssistantFindingType type) {
        var counts = findings.countBySeverity(AssistantFinding.Status.OPEN, type.name()).stream()
            .collect(Collectors.toMap(SeverityCount::getSeverity, SeverityCount::getFindingCount));
        var open = new AssistantFindingOpenCounts(counts.getOrDefault(AssistantFinding.Severity.INFO, 0L),
            counts.getOrDefault(AssistantFinding.Severity.WARNING, 0L), counts.getOrDefault(AssistantFinding.Severity.CRITICAL, 0L));
        // 심각도가 늘었는데 위에 더하지 않으면 그 건수가 조용히 빠진다 — 틀린 건수를 돌려주지 않는다
        if (open.total() != counts.values().stream().mapToLong(Long::longValue).sum()) {
            throw new IllegalStateException("Assistant finding counts do not cover every severity");
        }
        return open;
    }

    @Override
    public Optional<AssistantFindingScan> findScan(AssistantFindingType type) {
        return scans.findById(type.name()).map(AssistantFindingScanEntity::toDomain);
    }
}
