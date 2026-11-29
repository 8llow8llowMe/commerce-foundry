package com.commercefoundry.domainlayer.member.adapter.in.web.dto.request;

import com.commercefoundry.domainlayer.member.application.command.MarketingConsentUpdateCommand;
import com.commercefoundry.domainlayer.member.application.exception.MemberValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;

/** 광고성 정보 수신 동의 저장 (#230 C2) — 화면의 두 체크 값을 그대로 보낸다. */
@Schema(description = "광고성 정보 수신 동의 저장")
public record MarketingConsentUpdateRequest(

    @Schema(description = "마케팅 정보 수신 동의", example = "true", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = MemberValidationMessage.MARKETING_REQUIRED)
    Boolean marketing,

    @Schema(description = "야간(21:00~08:00) 광고성 정보 수신 동의 — 마케팅 수신에 동의해야 true 일 수 있다", example = "false",
        requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = MemberValidationMessage.MARKETING_NIGHT_REQUIRED)
    Boolean night
) {

    @Schema(hidden = true)
    @AssertTrue(message = MemberValidationMessage.MARKETING_NIGHT_WITHOUT_MARKETING)
    public boolean isNightWithMarketing() {
        return !Boolean.TRUE.equals(night) || Boolean.TRUE.equals(marketing);
    }

    public MarketingConsentUpdateCommand toCommand() {
        return new MarketingConsentUpdateCommand(marketing, night);
    }
}
