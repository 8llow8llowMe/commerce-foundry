package com.commercefoundry.domainlayer.migration.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 성공한 상세 이미지 반영 작업이 본문을 바꿨는지의 구분.
 * 작업 결과는 마지막 실행의 것이라 0건을 "아무것도 바뀌지 않았다"고 단정하지 않는다 — 앞 실행이 본문을 바꾸고 응답만 잃었을 수 있다.
 */
@Getter
@RequiredArgsConstructor
public enum Cafe24DetailImageApplyOutcome implements CodeNameDescribable {

    REPLACED("본문에 반영됨",
        "고른 이미지 중 하나 이상을 상품 본문에서 바꿨습니다. 바뀐 수가 고른 수보다 적으면 앞선 실행이 먼저 바꿨거나, 본문에 없었거나, "
            + "저장된 이미지를 확인하지 못해 원본 주소가 남은 이미지가 있을 수 있습니다. 상품 본문을 확인해 주세요."),
    NO_NEW_REPLACEMENT("새로 바뀐 이미지 없음",
        "이번 실행에서 새로 바꾼 이미지가 없습니다. 실행할 때 상품 본문의 이미지 중에 고른 이미지의 원본 주소가 없었습니다. "
            + "앞선 실행이나 요청에서 이미 바뀌었거나 본문에서 그 이미지가 빠진 경우입니다. 상품 본문을 확인해 주세요."),
    UNKNOWN("확인할 수 없음", "반영 결과를 읽지 못했습니다. 상품 본문을 직접 확인해 주세요.");

    private final String displayName;
    private final String description;
}
