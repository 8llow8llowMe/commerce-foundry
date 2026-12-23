package com.commercefoundry.domainlayer.campaign.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignValidationMessage;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** 어드민 캠페인 쓰기 요청 (#230). 메시지는 단순 텍스트다. */
public final class MarketingCampaignAdminRequests {

    /** 한 줄 텍스트 — 제어문자와 줄 · 문단 구분자(U+2028 · U+2029)를 막는다. 짝 없는 서로게이트는 저장할 때 다른 글자로 바뀌므로 함께 막는다. */
    private static final String NO_CONTROL = "[^\\p{Cc}\\p{Cs}\\p{Zl}\\p{Zp}]*";
    private static final String LINE_BREAK_ONLY = "[\\r\\n[^\\p{Cc}\\p{Cs}]]*";

    private MarketingCampaignAdminRequests() {
    }

    @Schema(name = "MarketingCampaignCreateRequest", description = "캠페인 등록 요청 — 언제나 초안으로 만든다")
    public record Create(

        @Schema(description = "운영자가 구분하는 캠페인 이름 (1~100자, 제어문자 불가)", example = "봄 장바구니 안내")
        @NotBlank(message = CampaignValidationMessage.NAME)
        @Size(max = 100, message = CampaignValidationMessage.NAME)
        @Pattern(regexp = NO_CONTROL, message = CampaignValidationMessage.NAME)
        String name,

        @Schema(description = "시나리오 — 등록한 뒤 바꿀 수 없다. ABANDONED_CART · RESTOCK 만 활성화할 수 있고 나머지는 초안까지만 만든다", example = "ABANDONED_CART")
        @NotNull(message = CampaignValidationMessage.SCENARIO)
        MarketingScenario scenario,

        @Schema(description = "메시지 제목 (1~200자, 단순 텍스트, 제어문자 불가). 고객 이름 · 연락처 같은 개인정보를 적지 않는다", example = "장바구니에 담아 둔 상품이 있어요")
        @NotBlank(message = CampaignValidationMessage.MESSAGE_SUBJECT)
        @Size(max = 200, message = CampaignValidationMessage.MESSAGE_SUBJECT)
        @Pattern(regexp = NO_CONTROL, message = CampaignValidationMessage.MESSAGE_SUBJECT)
        String messageSubject,

        @Schema(description = "메시지 본문 (1~2000자, 단순 텍스트, 줄바꿈 외 제어문자 불가). 고객 이름 · 연락처 같은 개인정보를 적지 않는다", example = "담아 둔 상품을 다시 확인해 보세요.")
        @NotBlank(message = CampaignValidationMessage.MESSAGE_BODY)
        @Size(max = 2000, message = CampaignValidationMessage.MESSAGE_BODY)
        @Pattern(regexp = LINE_BREAK_ONLY, message = CampaignValidationMessage.MESSAGE_BODY)
        String messageBody
    ) {
        public MarketingCampaignCommands.Create toCommand() {
            return new MarketingCampaignCommands.Create(name, scenario, messageSubject, messageBody);
        }
    }

    @Schema(name = "MarketingCampaignUpdateRequest", description = "캠페인 내용 전체 교체 요청 — 시나리오는 바꿀 수 없다")
    public record Update(

        @Schema(description = "조회한 캠페인 버전", example = "0")
        @NotNull(message = CampaignValidationMessage.EXPECTED_VERSION)
        @PositiveOrZero(message = CampaignValidationMessage.EXPECTED_VERSION)
        Long expectedVersion,

        @Schema(description = "운영자가 구분하는 캠페인 이름 (1~100자, 제어문자 불가)", example = "봄 장바구니 안내")
        @NotBlank(message = CampaignValidationMessage.NAME)
        @Size(max = 100, message = CampaignValidationMessage.NAME)
        @Pattern(regexp = NO_CONTROL, message = CampaignValidationMessage.NAME)
        String name,

        @Schema(description = "메시지 제목 (1~200자, 단순 텍스트, 제어문자 불가). 고객 이름 · 연락처 같은 개인정보를 적지 않는다", example = "장바구니에 담아 둔 상품이 있어요")
        @NotBlank(message = CampaignValidationMessage.MESSAGE_SUBJECT)
        @Size(max = 200, message = CampaignValidationMessage.MESSAGE_SUBJECT)
        @Pattern(regexp = NO_CONTROL, message = CampaignValidationMessage.MESSAGE_SUBJECT)
        String messageSubject,

        @Schema(description = "메시지 본문 (1~2000자, 단순 텍스트, 줄바꿈 외 제어문자 불가). 고객 이름 · 연락처 같은 개인정보를 적지 않는다", example = "담아 둔 상품을 다시 확인해 보세요.")
        @NotBlank(message = CampaignValidationMessage.MESSAGE_BODY)
        @Size(max = 2000, message = CampaignValidationMessage.MESSAGE_BODY)
        @Pattern(regexp = LINE_BREAK_ONLY, message = CampaignValidationMessage.MESSAGE_BODY)
        String messageBody
    ) {
        public MarketingCampaignCommands.Update toCommand(long campaignId) {
            return new MarketingCampaignCommands.Update(campaignId, expectedVersion, name, messageSubject, messageBody);
        }
    }

    @Schema(name = "MarketingCampaignChangeStatusRequest", description = "캠페인 활성화 · 일시중지 · 종료 요청")
    public record ChangeStatus(

        @Schema(description = "조회한 캠페인 버전. 이미 그 상태면 버전이 오래돼도 변경 없이 성공한다", example = "0")
        @NotNull(message = CampaignValidationMessage.EXPECTED_VERSION)
        @PositiveOrZero(message = CampaignValidationMessage.EXPECTED_VERSION)
        Long expectedVersion
    ) {
        public MarketingCampaignCommands.ChangeStatus toCommand(long campaignId) {
            return new MarketingCampaignCommands.ChangeStatus(campaignId, expectedVersion);
        }
    }
}
