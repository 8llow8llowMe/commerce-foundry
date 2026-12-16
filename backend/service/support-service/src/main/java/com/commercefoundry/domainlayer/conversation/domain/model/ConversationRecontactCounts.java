package com.commercefoundry.domainlayer.conversation.domain.model;

import java.util.Optional;

/**
 * 재문의 관측 결과 (#472). 분모는 관측 창 전체에서 소유자를 식별할 수 있었던 최초 종료 대화 수, 분자는 그중 창 안에 같은 소유자의 새 접수가 있었던 수다.
 * 조건을 만족하는 원 대화가 없으면 둘 다 0이다.
 */
public record ConversationRecontactCounts(long eligibleTerminalCount, long recontactedCount) {

    /** 분모가 0이면 비어 있다. 양수 분모의 분자 0은 계산된 0이다. 건수가 비율을 만들 수 없으면 {@link IllegalArgumentException} 이다. */
    public Optional<ConversationRecontactRate> recontactRate() {
        return ConversationRecontactRate.fromCounts(recontactedCount, eligibleTerminalCount);
    }
}
