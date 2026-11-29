package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum ConversationActorType implements CodeNameDescribable {
    CUSTOMER("회원 고객"),
    GUEST("비회원 고객"),
    ADMIN("운영자"),
    SYSTEM("자동 처리");

    private final String displayName;
}
