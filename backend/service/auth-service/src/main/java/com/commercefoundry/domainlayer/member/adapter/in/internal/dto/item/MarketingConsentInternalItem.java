package com.commercefoundry.domainlayer.member.adapter.in.internal.dto.item;

import io.swagger.v3.oas.annotations.media.Schema;

public record MarketingConsentInternalItem(
    @Schema(description = "회원 ID", example = "1")
    String memberId,

    @Schema(description = "현재 고객 계정의 최신 마케팅 동의 여부. 회원/이력이 없거나 철회한 경우 false")
    boolean marketingAgreed,

    @Schema(description = "최신 야간(21:00~08:00) 광고성 정보 수신 동의 여부 (#230 C2, 추가 칸). 마케팅 동의가 false 면 늘 false")
    boolean nightAgreed
) {

    public MarketingConsentInternalItem(String memberId, boolean marketingAgreed) {
        this(memberId, marketingAgreed, false);
    }
}
