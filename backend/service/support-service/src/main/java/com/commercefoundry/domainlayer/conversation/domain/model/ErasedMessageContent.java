package com.commercefoundry.domainlayer.conversation.domain.model;

import java.util.Map;
import java.util.Set;

/**
 * 보존 기간이 지나 지운 메시지의 고정 문구(#470). 본문 칸은 비울 수 없고 화면도 빈 본문을 받지 않아 문구로 덮는다.
 * 지웠는지는 따로 저장하지 않고 본문이 이 문구인지로 안다 — 고객이 같은 문구를 써도 지울 것이 없으니 결과가 같다.
 */
public final class ErasedMessageContent {
    private static final Map<ConversationLocale, String> CURRENT = Map.of(
        ConversationLocale.KO, "보존 기간이 지나 삭제된 메시지입니다.",
        ConversationLocale.EN, "This message was deleted after its retention period.");
    /** 문구를 바꾸면 이전 문구도 여기에 남긴다. 빼면 이미 지운 메시지를 본문으로 보고 응답 · 재실행이 어긋난다. */
    private static final Set<String> ALL = Set.copyOf(CURRENT.values());

    private ErasedMessageContent() {
    }

    public static String forLocale(ConversationLocale locale) {
        return CURRENT.get(locale);
    }

    public static boolean isErased(String content) {
        return ALL.contains(content);
    }

    public static Set<String> all() {
        return ALL;
    }
}
