package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item.ReorderSuggestionAdminItem;
import com.commercefoundry.persistence.dto.PageResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@Schema(description = "재주문 추천 목록. 아직 계산 전이면 calculatedAt · 계산 기준이 null 이고 stale=true, 빈 목록이다")
public record ReorderSuggestionListResponse(

    @Schema(description = "마지막 계산 시각. 계산 전이면 null", nullable = true)
    Instant calculatedAt,

    @Schema(description = "계산 전이거나 마지막 계산이 오래돼 지금 재고와 다를 수 있다")
    boolean stale,

    @Schema(description = "계산에 쓴 판매 기간(일)", nullable = true)
    Integer salesWindowDays,

    @Schema(description = "계산에 쓴 기본 납기(일). 기본 납기를 두지 않았으면 null", nullable = true)
    Integer defaultLeadTimeDays,

    @Schema(description = "계산에 쓴 안전 일수", nullable = true)
    Integer safetyDays,

    @Schema(description = "계산에 쓴 보충 주기(일) — 한 번 주문으로 버틸 기간", nullable = true)
    Integer coverDays,

    @Schema(description = "추천 목록. 지금 주문 필요 → 납기 입력 필요 → 재고 충분 → 최근 판매 없음, 같은 상태는 버틸 일수가 짧은 순")
    PageResponse<ReorderSuggestionAdminItem> suggestions
) {
}
