package com.commercefoundry.domainlayer.settlement.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 매출일 하루의 정산 상태. 전이는 {@link SettlementDay} 의 도메인 메서드로만 일어난다. */
@Getter
@RequiredArgsConstructor
public enum SettlementDayStatus implements CodeNameDescribable {

    COLLECTING("수집 중", "한 실행이 이 매출일을 잡고 PG 정산 내역을 수집하고 있습니다."),
    COLLECTED("수집 완료", "PG 정산 내역을 수집했고 대사를 기다리고 있습니다."),
    RECONCILED("대사 완료", "PG 정산 내역과 결제 기록을 대조했습니다."),
    FAILED("실행 실패", "마지막 실행이 수집 · 대사를 마치지 못했습니다. 다시 실행해야 합니다.");

    private final String displayName;
    private final String description;
}
