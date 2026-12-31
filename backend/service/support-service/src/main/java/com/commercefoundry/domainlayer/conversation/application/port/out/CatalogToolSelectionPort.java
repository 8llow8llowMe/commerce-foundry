package com.commercefoundry.domainlayer.conversation.application.port.out;

import java.util.List;
import java.util.Optional;

/** 고객 질문에 맞는 등록된 공개 읽기 도구 이름 하나를 모델이 고른다. 상품 · 회원 · 주문 식별자는 주고받지 않는다. */
public interface CatalogToolSelectionPort {

    /**
     * @param maskedQuestion 저장된 마스킹 본문
     * @return {@code tools} 에 있는 이름. 맞는 도구가 없다고 답하면 빈 값
     */
    Optional<String> select(long conversationId, long sourceCustomerMessageId, String maskedQuestion, List<ToolOption> tools);

    record ToolOption(String name, String description) {
    }
}
