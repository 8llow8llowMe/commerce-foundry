package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.util.function.Predicate;

/**
 * 고객에게 먼저 흘릴 답변 텍스트의 원천(#222). 어디서 끊어 주든 상관없다 — 문장으로 모아 검사하는 것은 {@link FaqAnswerStreamProcessor} 다.
 * 지금은 게시 본문뿐이고, 생성 답변을 붙일 때 이 자리를 바꾼다. DB 트랜잭션 밖에서 불린다.
 */
public interface AnswerTextSource {

    /**
     * @param evidence 답변의 근거이자 저장될 본문과 같은 값(마스킹됨)
     * @param sink     텍스트 조각을 순서대로 받는다. {@code false} 를 돌려주면 더 보내지 않고 끝낸다
     */
    void stream(String evidence, Predicate<String> sink);
}
