package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 상담 본문을 보존 정리에서 빼는 사유(#470). 자유 입력을 받지 않는다. */
@Getter
@RequiredArgsConstructor
public enum ConversationRetentionHoldReason implements CodeNameDescribable {
    CUSTOMER_DISPUTE("고객 분쟁", "고객과 다투는 중이라 상담 내용을 근거로 남깁니다."),
    PAYMENT_DISPUTE("결제 분쟁", "결제 취소 · 이의 제기에 쓸 상담 내용을 남깁니다."),
    LEGAL_REQUEST("법적 · 기관 요청", "법원 · 수사 기관 · 분쟁 조정 기관이 보존을 요청했습니다."),
    INCIDENT_INVESTIGATION("사고 조사", "보안 · 운영 사고를 조사하는 동안 상담 내용을 남깁니다.");

    private final String displayName;
    private final String description;
}
