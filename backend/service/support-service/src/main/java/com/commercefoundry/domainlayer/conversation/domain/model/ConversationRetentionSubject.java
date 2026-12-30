package com.commercefoundry.domainlayer.conversation.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 보존 기간을 판정할 대화 하나의 사실(#470). 본문은 담지 않는다.
 *
 * @param lastEndedAt 마지막으로 해결 · 종료된 시각(기산점). 종료 기록이 없으면 null
 * @param remainingMessages 본문을 아직 지우지 않은 메시지 수
 * @param held 보존 보류가 걸려 있는지
 */
public record ConversationRetentionSubject(long conversationId, boolean memberConversation, ConversationLocale locale, ConversationStatus status,
                                           InquiryCategory inquiryCategory, InquiryUrgency inquiryUrgency, Instant lastEndedAt,
                                           AgentTrace agentTrace, long remainingMessages, boolean held) {
    public ConversationRetentionSubject {
        Objects.requireNonNull(locale);
        Objects.requireNonNull(status);
        Objects.requireNonNull(agentTrace);
    }

    /**
     * 상담원에게 이관된 흔적. 하나라도 있으면 이관된 대화다.
     *
     * @param handoffRecorded 이관 요청 · 배정 전이 기록. 고객이 취소한 이관도 기록은 남는다
     */
    public record AgentTrace(boolean assigned, boolean handoffReasonPresent, boolean handoffRecorded, boolean agentMessaged) {
        public static final AgentTrace NONE = new AgentTrace(false, false, false, false);

        boolean involved() {
            return assigned || handoffReasonPresent || handoffRecorded || agentMessaged;
        }
    }

    /** 끝난 시각을 아는 종료 대화인지. 열린 대화와 종료 기록이 없는 대화는 기산점이 없어 지우지 않는다. */
    public boolean ended() {
        return !status.isOpen() && lastEndedAt != null;
    }

    /** 보존 기간만 지나면 지울 수 있는 대화인지. 보류가 걸려 있으면 얼마가 지났든 지우지 않는다. */
    public boolean erasable() {
        return !held && ended() && remainingMessages > 0;
    }

    /**
     * 분류 칸은 뒤 메시지가 앞 분류를 덮으므로({@link Conversation#recordInquiry}) 고객 본문을 다시 본 결과도 함께 받는다.
     * 긴급도가 NORMAL 이 아니면 저장 때 가린 민감 정보처럼 본문만으로는 다시 알 수 없는 까닭이 있었던 대화다.
     *
     * @param customerMessagesRoutine 고객 메시지가 모두 단순 문의로 확인됐는지
     */
    public ConversationRetentionClass retentionClass(boolean customerMessagesRoutine) {
        boolean routineCategory = inquiryCategory == InquiryCategory.DELIVERY || inquiryCategory == InquiryCategory.SIZE;
        if (agentTrace.involved() || !routineCategory || inquiryUrgency != InquiryUrgency.NORMAL || !customerMessagesRoutine) {
            return ConversationRetentionClass.DISPUTE_RECORD;
        }
        return memberConversation ? ConversationRetentionClass.MEMBER_INQUIRY : ConversationRetentionClass.GUEST_INQUIRY;
    }
}
