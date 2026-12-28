package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response;

import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.item.WithdrawalBlockerItem;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Builder;

@Builder
@Schema(description = "탈퇴 가능 여부 미리보기")
public record WithdrawalPreviewResponse(

    @Schema(description = "탈퇴 기능이 켜져 있으면 true. false 면 withdrawable 이 true 여도 탈퇴 요청은 503(AUTH_071)이다. 나머지 칸은 이 값과 무관하게 채운다", example = "false")
    boolean enabled,

    @Schema(description = "탈퇴를 막는 주문 · 클레임이 없으면 true — blockers 가 비었을 때만 true 다. 기능이 켜져 있는지는 enabled 로 본다", example = "false")
    boolean withdrawable,

    @Schema(description = "탈퇴를 막는 사유. 0 건인 사유는 싣지 않고 정해진 순서(ORDER_IN_PROGRESS → ORDER_AWAITING_PURCHASE_CONFIRMATION → "
        + "CLAIM_IN_PROGRESS → REFUND_UNRESOLVED)로 낸다. 없으면 빈 배열")
    List<WithdrawalBlockerItem> blockers,

    @Schema(description = "연결된 간편 로그인 제공자(kakao · naver — 소셜 계정 목록 API 와 같은 소문자 표기). 탈퇴하면 함께 끊긴다는 안내용이다. 없으면 빈 배열", example = "[\"kakao\"]")
    List<String> socialProviders
) {
}
