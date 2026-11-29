package com.commercefoundry.domainlayer.member.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** 광고성 정보 수신 동의 저장 결과 (#230 C2) — 화면의 처리 결과 안내에 쓴다. */
@Schema(description = "광고성 정보 수신 동의 저장 결과")
public record MarketingConsentResponse(

    @Schema(description = "마케팅 정보 수신 동의 여부", example = "true")
    boolean marketingAgreed,

    @Schema(description = "야간 광고성 정보 수신 동의 여부", example = "false")
    boolean nightAgreed,

    @Schema(description = "이번 요청으로 동의 · 철회가 처리됐는지 — 같은 값을 다시 보내면 false", example = "true")
    boolean changed,

    @Schema(description = "처리 시각(ISO-8601 UTC). 바뀐 것이 없으면 null", example = "2026-11-29T03:00:00Z", nullable = true)
    Instant processedAt
) {
}
