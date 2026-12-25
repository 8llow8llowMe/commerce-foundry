package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 고객 메시지의 규칙 분류(#222). 어드민 상담 큐의 필터 · 표시에만 쓴다. */
@Getter
@RequiredArgsConstructor
public enum InquiryCategory implements CodeNameDescribable {
    ORDER("주문", "주문 · 결제 문의입니다."),
    DELIVERY("배송", "배송 · 송장 문의입니다."),
    EXCHANGE_RETURN("교환 · 반품", "교환 · 반품 · 환불 문의입니다."),
    SIZE("사이즈", "사이즈 · 치수 문의입니다."),
    OTHER("기타", "다른 분류에 들지 않는 문의입니다.");

    private final String displayName;
    private final String description;
}
