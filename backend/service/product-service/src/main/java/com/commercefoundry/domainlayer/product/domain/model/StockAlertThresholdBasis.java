package com.commercefoundry.domainlayer.product.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 품절 임박 판정에 실제로 쓴 기준의 출처(#229 B안). 어드민 · internal 응답은 {@code {code, name, description}} 으로 내린다. */
@Getter
@RequiredArgsConstructor
public enum StockAlertThresholdBasis implements CodeNameDescribable {

    FIXED("고정 기준", "운영자가 입력한 기준 수량으로 판정했습니다."),
    SALES_VELOCITY("판매 속도 기준", "최근 판매 속도로 계산한 재주문 시점 수량이 고정 기준보다 커서 그 값으로 판정했습니다.");

    private final String displayName;
    private final String description;

    /** 판매 속도 기준 값이 있고 고정 기준보다 클 때만 판매 속도 기준이다. 같으면 고정 기준으로 본다. */
    public static StockAlertThresholdBasis resolve(long configuredThresholdQuantity, Long velocityThresholdQuantity) {
        return velocityThresholdQuantity != null && velocityThresholdQuantity > configuredThresholdQuantity ? SALES_VELOCITY : FIXED;
    }
}
