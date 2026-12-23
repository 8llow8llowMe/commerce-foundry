package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** AI 판단 이관의 세부 사유(#1783). 여러 개에 해당하면 먼저 선언한 것 하나만 남기므로 <b>선언 순서가 우선순위</b>다. */
@Getter
@RequiredArgsConstructor
public enum HandoffReasonDetail implements CodeNameDescribable {
    INCIDENT("오배송 · 파손 · 분쟁 · 결제 사고"),
    SENSITIVE_INFO("민감 정보"),
    MONETARY("배상 · 지급 요구 · 법적 조치"),
    APPROVAL("승인 · 예외 · 보상 요청"),
    ORDER_CHANGE("주문 변경 · 취소"),
    RETURN_EXCHANGE("교환 · 반품 · 환불 요청"),
    COMPLAINT("불만 · 상담원 요청");

    private final String displayName;
}
