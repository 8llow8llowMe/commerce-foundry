package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 고객 메시지의 긴급도(#222). <b>선언 순서가 낮은 것부터</b>다 — 대화의 긴급도는 이 순서로만 올라간다. */
@Getter
@RequiredArgsConstructor
public enum InquiryUrgency implements CodeNameDescribable {
    NORMAL("보통", "사람 확인이 필요한 표현이 없는 문의입니다."),
    ELEVATED("확인 필요", "상담원이 직접 확인해야 하는 문의입니다."),
    URGENT("긴급", "오배송 · 파손 · 결제 사고처럼 먼저 처리해야 하는 문의입니다.");

    private final String displayName;
    private final String description;
}
