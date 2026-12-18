package com.commercefoundry.domainlayer.operationsassistant.application.info;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import java.time.Instant;

/**
 * 어드민 탐지 결과 목록 한 행 (#224 P3-1). 운영자가 읽는 칸만 담는다 — 단계 · 알린 단계 · 관측 수 · 버전은 넣지 않는다.
 *
 * @param sourceId 원천 아이디(종류별 — 미출고는 주문, 미처리 반품은 클레임)
 * @param linkPath 원천 상세 콘솔 경로({@code /admin/...})
 * @param resolvedAt 닫은 시각. OPEN 이면 null
 */
public record AssistantFindingSummaryInfo(
    long findingId, AssistantFindingType type, AssistantFinding.Status status, AssistantFinding.Severity severity, long sourceId, String linkPath,
    Instant occurredAt, Instant firstDetectedAt, Instant lastSeenAt, Instant resolvedAt
) {
}
