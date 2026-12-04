package com.commercefoundry.domainlayer.settlement.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 결제 하나의 PG 수수료를 얼마나 믿을 수 있는가 (#362). 판정은 {@link SettlementPaymentFee#assess} 한 곳이다. */
@Getter
@RequiredArgsConstructor
public enum SettlementPaymentFeeStatus implements CodeNameDescribable {

    CONFIRMED("확정", "대사를 마친 PG 정산 수수료입니다. 조회 시점에 이 결제의 승인 · 취소가 모두 PG 정산에 반영돼 있습니다. 이후 취소 · 반품이 생기면 다시 잠정이 됩니다."),
    PROVISIONAL("잠정", "PG 정산 수수료를 수집했지만 대사가 끝나지 않았거나, 맞지 않는 거래가 있거나, 아직 반영되지 않았거나 결과를 모르는 승인 · 취소가 있어 바뀔 수 있습니다."),
    UNAVAILABLE("알 수 없음", "이 결제의 PG 정산 거래가 수집되지 않았거나 거래 통화가 결제 통화와 달라 수수료를 알 수 없습니다.");

    private final String displayName;
    private final String description;
}
