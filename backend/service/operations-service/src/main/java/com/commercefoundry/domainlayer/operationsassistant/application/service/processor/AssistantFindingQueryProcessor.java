package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingSearchCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingSummaryInfo;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingQueryPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/**
 * 어드민 탐지 결과 목록 (#224 P3-1). 보이는 종류 = 운영자 역할의 종류별 조회 권한 ∩ 켜진 종류(공통 스캔 플래그와 종류 플래그가 모두 켜짐)다.
 *
 * <p>꺼진 종류를 숨기는 이유: 플래그를 끄면 스캔이 그 종류를 건드리지 않아 OPEN 행이 닫히지 않고 남는다 — 보여 주면 이미 처리된 건이 할 일로 보인다.
 * 모르는 종류 · 권한 밖 · 꺼진 종류를 거르면 403 이 아니라 빈 페이지다(작업 목록 {@code JobQueryProcessor} 와 같다). 보이는 종류가 없으면 DB 를 읽지 않는다.
 *
 * <p>종류를 더할 때 아래 세 switch 가 컴파일 오류로 조회 권한 · 플래그 · 콘솔 경로를 정하라고 요구한다. 트랜잭션은 부른 Facade 가 건다.
 */
@Component
@RequiredArgsConstructor
public class AssistantFindingQueryProcessor {

    private final AssistantFindingQueryPort queryPort;
    private final AssistantFindingProperties properties;

    public Page<AssistantFindingSummaryInfo> search(AssistantFindingSearchCommand command, Set<AdminPermission> permissions) {
        EnumSet<AssistantFindingType> types = visibleTypes(permissions);
        if (command.type() != null) {
            // 이름 비교로 고른다 — 모르는 종류 문자열을 valueOf 로 바꾸지 않는다(예외 없이 빈 페이지)
            types.removeIf(type -> !type.name().equals(command.type()));
        }
        if (types.isEmpty()) {
            return Page.empty(PageRequest.of(command.page(), command.size()));
        }
        return queryPort.findPage(command.status().toStatus(), types, command.page(), command.size()).map(AssistantFindingQueryProcessor::toInfo);
    }

    /** 역할 권한으로 볼 수 있고 지금 켜져 있는 종류(호출자가 고칠 수 있는 새 집합). */
    EnumSet<AssistantFindingType> visibleTypes(Set<AdminPermission> permissions) {
        var types = EnumSet.noneOf(AssistantFindingType.class);
        Arrays.stream(AssistantFindingType.values())
            .filter(type -> permissions.contains(readPermission(type)) && enabled(type))
            .forEach(types::add);
        return types;
    }

    /** 종류별 조회 권한 — 그 종류의 알림 수신자 권한과 같다(미출고 {@code FULFILLMENT_READ} · 미처리 반품 {@code ORDER_READ}). */
    static AdminPermission readPermission(AssistantFindingType type) {
        return switch (type) {
            case OVERDUE_FULFILLMENT -> AdminPermission.FULFILLMENT_READ;
            case UNRESOLVED_RETURN -> AdminPermission.ORDER_READ;
        };
    }

    private boolean enabled(AssistantFindingType type) {
        if (!properties.scan().enabled()) {
            return false;
        }
        return switch (type) {
            case OVERDUE_FULFILLMENT -> properties.overdueFulfillment().enabled();
            case UNRESOLVED_RETURN -> properties.unresolvedReturn().enabled();
        };
    }

    /** 원천 상세 콘솔 경로. 알림 링크와 같이 {@code /admin} 아래로 적는다 — 콘솔은 앞의 {@code /admin} 한 마디를 떼어 연다. */
    static String linkPath(AssistantFindingType type, long sourceId) {
        return switch (type) {
            case OVERDUE_FULFILLMENT -> "/admin/orders/" + sourceId;
            case UNRESOLVED_RETURN -> "/admin/claims/" + sourceId;
        };
    }

    private static AssistantFindingSummaryInfo toInfo(AssistantFinding finding) {
        return new AssistantFindingSummaryInfo(finding.id(), finding.type(), finding.status(), finding.severity(), finding.sourceId(),
            linkPath(finding.type(), finding.sourceId()), finding.occurredAt(), finding.firstDetectedAt(), finding.lastSeenAt(), finding.resolvedAt());
    }
}
