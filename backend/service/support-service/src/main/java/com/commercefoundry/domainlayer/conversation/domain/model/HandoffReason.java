package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum HandoffReason implements CodeNameDescribable {
    CUSTOMER_REQUEST("고객 요청"),
    AI_DECISION("AI 판단"),
    AI_FAILURE("AI 응답 실패");

    private final String displayName;
}
