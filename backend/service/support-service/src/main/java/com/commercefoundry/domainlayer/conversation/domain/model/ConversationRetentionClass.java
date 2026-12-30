package com.commercefoundry.domainlayer.conversation.domain.model;

/** 상담 본문의 보존 구분(#470). 단순 문의로 확인되지 않은 대화는 모두 {@link #DISPUTE_RECORD} 다. */
public enum ConversationRetentionClass {
    /** 교환 · 환불 · 파손 · 오배송 · 결제 문의, 상담원에게 이관된 대화, 종류가 불확실한 대화. */
    DISPUTE_RECORD,
    /** 회원의 단순 문의. */
    MEMBER_INQUIRY,
    /** 비회원의 단순 문의. */
    GUEST_INQUIRY
}
