package com.commercefoundry.domainlayer.conversation.domain.model;

/** 탈퇴한 회원의 상담 실시간 연결을 모두 끊는 신호(#1932). 대화를 가리지 않고 비회원 연결은 대상이 아니다. */
public record ConversationStreamMemberDisconnect(long memberId) {

    public ConversationStreamMemberDisconnect {
        if (memberId <= 0) {
            throw new IllegalArgumentException("Member id must be positive");
        }
    }

    /** 회원 아이디를 로그 · 예외에 싣지 않는다. */
    @Override
    public String toString() {
        return "ConversationStreamMemberDisconnect[]";
    }
}
