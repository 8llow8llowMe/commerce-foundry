package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingSearchCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingSummaryInfo;
import com.commercefoundry.domainlayer.operationsassistant.application.model.AssistantFindingStatusFilter;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingQueryPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/**
 * 어드민 탐지 결과 목록 (#224 P3-1). 보이는 종류 = 운영자 역할의 종류별 조회 권한 ∩ (OPEN 조회면) 켜진 종류다. 조회 권한 · 켜짐 · 콘솔 경로는
 * 정기 스캔과 같은 {@link AssistantFindingTypePolicy} 판정을 쓴다.
 *
 * <p>꺼진 종류를 OPEN 에서만 숨기는 이유: 플래그를 끄면 스캔이 그 종류를 건드리지 않아 OPEN 행이 닫히지 않고 남는다 — 보여 주면 이미 처리된 건이 할 일로 보인다.
 * RESOLVED · EXPIRED 는 닫힌 이력이라 꺼져도 권한만 맞으면 보인다.
 * 모르는 종류 · 권한 밖 · 꺼진 종류를 거르면 403 이 아니라 빈 페이지다(작업 목록 {@code JobQueryProcessor} 와 같다). 보이는 종류가 없으면 DB 를 읽지 않는다.
 * 트랜잭션은 부른 Facade 가 건다.
 */
@Component
@RequiredArgsConstructor
public class AssistantFindingQueryProcessor {

    private final AssistantFindingQueryPort queryPort;
    private final AssistantFindingTypePolicy policy;

    public Page<AssistantFindingSummaryInfo> search(AssistantFindingSearchCommand command, Set<AdminPermission> permissions) {
        EnumSet<AssistantFindingType> types = visibleTypes(command.status(), permissions);
        if (command.type() != null) {
            // 이름 비교로 고른다 — 모르는 종류 문자열을 valueOf 로 바꾸지 않는다(예외 없이 빈 페이지)
            types.removeIf(type -> !type.name().equals(command.type()));
        }
        if (types.isEmpty()) {
            return Page.empty(PageRequest.of(command.page(), command.size()));
        }
        return queryPort.findPage(command.status().toStatus(), types, command.page(), command.size()).map(AssistantFindingQueryProcessor::toInfo);
    }

    /** 그 이름의 종류를 이 권한으로 확인 필요(OPEN) 목록에서 볼 수 있으면 돌려준다. 모르는 종류 · 권한 밖 · 꺼진 종류는 구분하지 않고 비어 있다. */
    public Optional<AssistantFindingType> visibleOpenType(String typeName, Set<AdminPermission> permissions) {
        return visibleTypes(AssistantFindingStatusFilter.OPEN, permissions).stream().filter(type -> type.name().equals(typeName)).findFirst();
    }

    /** 그 종류에서 지금 확인이 필요한(OPEN) 결과의 심각도별 건수와 그 건수를 남긴 스캔의 상태. 권한 · 켜짐은 부르는 쪽이 먼저 본다. */
    public AssistantFindingOpenSnapshot openSnapshot(AssistantFindingType type) {
        return AssistantFindingOpenSnapshot.of(queryPort.countOpen(type), queryPort.findScan(type).orElse(null));
    }

    /** 역할 권한으로 볼 수 있고, OPEN 조회면 지금 켜져 있기도 한 종류(호출자가 고칠 수 있는 새 집합). */
    EnumSet<AssistantFindingType> visibleTypes(AssistantFindingStatusFilter status, Set<AdminPermission> permissions) {
        boolean openOnly = status == AssistantFindingStatusFilter.OPEN;
        var types = EnumSet.noneOf(AssistantFindingType.class);
        Arrays.stream(AssistantFindingType.values())
            .filter(type -> permissions.contains(AssistantFindingTypePolicy.readPermission(type)))
            .filter(type -> !openOnly || policy.enabled(type))
            .forEach(types::add);
        return types;
    }

    private static AssistantFindingSummaryInfo toInfo(AssistantFinding finding) {
        return new AssistantFindingSummaryInfo(finding.id(), finding.type(), finding.status(), finding.severity(), finding.sourceId(),
            AssistantFindingTypePolicy.linkPath(finding.type(), finding.sourceId()), finding.occurredAt(), finding.firstDetectedAt(), finding.lastSeenAt(),
            finding.resolvedAt());
    }
}
