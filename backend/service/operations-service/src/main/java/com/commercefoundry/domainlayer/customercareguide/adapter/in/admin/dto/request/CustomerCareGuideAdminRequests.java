package com.commercefoundry.domainlayer.customercareguide.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.customercareguide.application.command.CustomerCareGuideCommands;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public final class CustomerCareGuideAdminRequests {

    private CustomerCareGuideAdminRequests() {}

    public record Draft(
        @Schema(description = "최초 생성은 null, 이후에는 조회한 편집 버전")
        @PositiveOrZero(message = CustomerCareGuideValidationMessage.EXPECTED_VERSION)
        Long expectedVersion,

        @Schema(description = "배송 기간 안내 평문. 최대 4000 코드 단위이며 비우면 null")
        @Size(max = CustomerCareGuideValidationMessage.MAX_TEXT_LENGTH, message = CustomerCareGuideValidationMessage.DELIVERY_PERIOD)
        @Pattern(regexp = CustomerCareGuideValidationMessage.TEXT_PATTERN, message = CustomerCareGuideValidationMessage.DELIVERY_PERIOD)
        String deliveryPeriodText,

        @Schema(description = "교환·반품 안내 평문. 최대 4000 코드 단위이며 비우면 null")
        @Size(max = CustomerCareGuideValidationMessage.MAX_TEXT_LENGTH, message = CustomerCareGuideValidationMessage.EXCHANGE_RETURN)
        @Pattern(regexp = CustomerCareGuideValidationMessage.TEXT_PATTERN, message = CustomerCareGuideValidationMessage.EXCHANGE_RETURN)
        String exchangeReturnText
    ) {
        public CustomerCareGuideCommands.SaveDraft toCommand(String locale) {
            return new CustomerCareGuideCommands.SaveDraft(locale, expectedVersion, deliveryPeriodText, exchangeReturnText);
        }
    }

    public record Publish(
        @Schema(description = "게시할 초안을 확인한 시점의 편집 버전")
        @NotNull(message = CustomerCareGuideValidationMessage.EXPECTED_VERSION)
        @PositiveOrZero(message = CustomerCareGuideValidationMessage.EXPECTED_VERSION)
        Long expectedVersion,

        @Schema(description = "게시 내용 검토를 명시적으로 확인 (true 필수)")
        @NotNull(message = CustomerCareGuideValidationMessage.REVIEW_CONFIRMED)
        Boolean reviewConfirmed
    ) {
        public CustomerCareGuideCommands.Publish toCommand(String locale) {
            return new CustomerCareGuideCommands.Publish(locale, expectedVersion, Boolean.TRUE.equals(reviewConfirmed));
        }
    }
}
