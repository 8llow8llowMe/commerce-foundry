package com.commercefoundry.domainlayer.conversation.application.info;

import java.util.List;

/**
 * 순번 재구독 결과 (#470 PR-1a) — 지금 대화 상태와 {@code afterSeq} 다음 메시지(순번 오름차순, 마스킹 저장 본문).
 *
 * @param truncated 상한({@code support.stream.snapshot-max-messages})에서 잘렸다 — 클라이언트가 REST 커서로 나머지를 채운다
 */
public record ConversationStreamSnapshotInfo(ConversationInfo conversation, List<MessageInfo> messages, boolean truncated) {

    public ConversationStreamSnapshotInfo {
        messages = List.copyOf(messages);
    }
}
