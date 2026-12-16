package com.commercefoundry.domainlayer.conversation.application.info;

import java.util.List;

/**
 * 어드민 AI 답변 읽기 한 페이지(#472). 커서는 어드민 메시지 목록과 같은 메시지 순번이다 — {@code nextCursor} 는 마지막 답변의 순번이고,
 * 답변이 없으면 요청한 커서 그대로다.
 */
public record CsMessageFeedbackAiAnswerPageInfo(List<CsMessageFeedbackAiAnswerInfo> answers, boolean hasNext, long nextCursor) {

    public CsMessageFeedbackAiAnswerPageInfo {
        answers = List.copyOf(answers);
    }

    @Override
    public String toString() {
        return "CsMessageFeedbackAiAnswerPageInfo[count=" + answers.size() + ", hasNext=" + hasNext + ", nextCursor=" + nextCursor + "]";
    }
}
