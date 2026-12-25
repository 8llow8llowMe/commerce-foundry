package com.commercefoundry.domainlayer.conversation.application.model;

/**
 * 대화 이력을 읽는 쪽. 고객 · 상담원 메시지는 모두에게 보이고, AI 메시지는 공개로 판정한 두 종류만 독자별로 연다(#222).
 * 고객 공개 범위는 {@code Message.isPublicAiAnswer} 와 같다. 근거 없는 저장 전용 AI 메시지는 누구에게도 나가지 않는다.
 */
public enum MessageAudience {
    /** 회원 본인 — 게시 FAQ 답변과 배송 자동 답변 */
    MEMBER(true, true),
    /** 비회원 본인 — 게시 FAQ 답변 */
    GUEST(true, false),
    /** 어드민 상담 화면 — AI 본문은 피드백 경로(#472)로만 본다 */
    STAFF(false, false);

    private final boolean faqAnswers;
    private final boolean shipmentAnswers;

    MessageAudience(boolean faqAnswers, boolean shipmentAnswers) {
        this.faqAnswers = faqAnswers;
        this.shipmentAnswers = shipmentAnswers;
    }

    public boolean readsFaqAnswers() {
        return faqAnswers;
    }

    public boolean readsShipmentAnswers() {
        return shipmentAnswers;
    }
}
