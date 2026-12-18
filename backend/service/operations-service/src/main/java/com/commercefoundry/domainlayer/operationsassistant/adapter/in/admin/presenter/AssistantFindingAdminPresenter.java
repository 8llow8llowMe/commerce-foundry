package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.item.AssistantFindingAdminItem;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingSummaryInfo;
import com.commercefoundry.persistence.dto.PageResponse;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

@Component
public class AssistantFindingAdminPresenter {

    /** 페이지 정보(전체 건수 포함)는 그대로 두고 항목만 바꾼다. 아이디는 문자열이다. */
    public PageResponse<AssistantFindingAdminItem> toPageResponse(Page<AssistantFindingSummaryInfo> findings) {
        return PageResponse.of(findings).map(AssistantFindingAdminPresenter::toItem);
    }

    private static AssistantFindingAdminItem toItem(AssistantFindingSummaryInfo finding) {
        return AssistantFindingAdminItem.builder()
            .findingId(Long.toString(finding.findingId()))
            .type(finding.type().toMetadata())
            .status(finding.status().toMetadata())
            .severity(finding.severity().toMetadata())
            .sourceId(Long.toString(finding.sourceId()))
            .linkPath(finding.linkPath())
            .occurredAt(finding.occurredAt())
            .firstDetectedAt(finding.firstDetectedAt())
            .lastSeenAt(finding.lastSeenAt())
            .resolvedAt(finding.resolvedAt())
            .build();
    }
}
