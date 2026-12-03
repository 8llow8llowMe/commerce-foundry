package com.commercefoundry.domainlayer.conversation.application.port.out;

/** 같은 언어의 게시 FAQ 후보 1건에 대한 모델의 제시·보류 선택. 모델 문구는 사용할 수 없다. */
public interface FaqDecisionPort {
    boolean permitsAnswer(long conversationId, long sourceCustomerMessageId, String publishedTitle);
}
