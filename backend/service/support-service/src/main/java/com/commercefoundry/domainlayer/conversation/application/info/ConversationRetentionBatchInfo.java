package com.commercefoundry.domainlayer.conversation.application.info;

/**
 * 상담 본문 보존 정리 한 묶음의 결과(#470). 건수만 담는다 — 본문 · 대화 아이디를 로그로 넘기지 않으려고 커서 말고는 식별자를 두지 않는다.
 *
 * @param lastConversationId 다음 묶음의 커서 — 지운 대화가 아니라 살펴본 마지막 후보다
 * @param hasMore 후보가 묶음을 가득 채웠는지
 */
public record ConversationRetentionBatchInfo(long lastConversationId, boolean hasMore, Counts counts) {

    /**
     * @param messages 지운(미리보기면 지울) 메시지 수
     * @param disputeRecords 3년이 지나 지운 대화 — 3년이 지나면 본문을 읽지 않으므로 단순 문의도 여기에 센다
     * @param retained 후보였지만 다시 확인해 남긴 대화 — 보존 기간이 더 긴 구분이거나 그 사이 상태 · 종료 시각이 바뀌었거나 보류가 걸렸다.
     *     처음부터 보류한 대화는 후보가 아니라 세지 않는다
     * @param locked 다른 트랜잭션이 잠그고 있어 건너뛴 대화 — 다음 실행이 다시 집는다
     */
    public record Counts(long messages, int disputeRecords, int memberInquiries, int guestInquiries, int retained, int locked) {
        public static final Counts ZERO = new Counts(0, 0, 0, 0, 0, 0);

        public int conversations() {
            return disputeRecords + memberInquiries + guestInquiries;
        }

        public Counts plus(Counts other) {
            return new Counts(messages + other.messages, disputeRecords + other.disputeRecords, memberInquiries + other.memberInquiries,
                guestInquiries + other.guestInquiries, retained + other.retained, locked + other.locked);
        }
    }
}
