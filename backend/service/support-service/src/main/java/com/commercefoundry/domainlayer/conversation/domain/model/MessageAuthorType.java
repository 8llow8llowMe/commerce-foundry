package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 고객 응답은 코드만(제어 코드 예외), 어드민 응답은 {@code {code, name, description}} 으로 내린다. */
@Getter
@RequiredArgsConstructor
public enum MessageAuthorType implements CodeNameDescribable {
    CUSTOMER("고객"),
    /** 담당 상담원(#471 A3). 작성자 칸은 상담원의 회원 아이디다. */
    AGENT("상담원"),
    /** 같은 대화의 고객 메시지를 원본으로 저장하는 서버 내부 응답(#470). */
    AI("AI");

    private final String displayName;
}
