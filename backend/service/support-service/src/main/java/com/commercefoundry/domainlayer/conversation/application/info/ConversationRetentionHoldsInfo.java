package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold;
import java.util.List;
import java.util.Optional;

/**
 * 대화 하나의 보존 보류 상태(#470).
 *
 * @param contentErased 이미 지운 메시지가 하나라도 있는지. 보류가 걸려 있고 이 값이 false 면 정리는 그 대화의 본문을 지우지 않는다
 * @param holds 최근 것부터, 걸려 있는 보류도 들어 있다
 */
public record ConversationRetentionHoldsInfo(long conversationId, boolean contentErased, List<ConversationRetentionHold> holds) {

    public Optional<ConversationRetentionHold> activeHold() {
        return holds.stream().filter(ConversationRetentionHold::active).findFirst();
    }

    /** @param created 이번 요청이 새로 걸었는지. 같은 사유로 이미 걸려 있었으면 false */
    public record Placed(ConversationRetentionHoldsInfo state, boolean created) {
    }
}
