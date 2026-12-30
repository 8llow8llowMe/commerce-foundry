package com.commercefoundry.domainlayer.conversation.domain.model;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionClass.DISPUTE_RECORD;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionClass.GUEST_INQUIRY;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionClass.MEMBER_INQUIRY;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionSubject.AgentTrace;
import java.time.Instant;
import java.time.Period;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** 보존 구분 · 만료 경계 · 고정 문구(#470)의 도메인 규칙. */
class ConversationRetentionTest {

    private static final Instant ENDED_AT = Instant.parse("2026-01-01T00:00:00Z");

    @ParameterizedTest
    @CsvSource({"DELIVERY", "SIZE"})
    @DisplayName("배송 · 사이즈이고 긴급도가 보통이고 이관이 없고 본문이 단순하면 소유자에 따라 회원 · 비회원 문의다")
    void routineInquiries(InquiryCategory category) {
        assertThat(subject(true, category, InquiryUrgency.NORMAL, AgentTrace.NONE).retentionClass(true)).isEqualTo(MEMBER_INQUIRY);
        assertThat(subject(false, category, InquiryUrgency.NORMAL, AgentTrace.NONE).retentionClass(true)).isEqualTo(GUEST_INQUIRY);
    }

    @ParameterizedTest
    @CsvSource({
        "ORDER, NORMAL, true", "EXCHANGE_RETURN, NORMAL, true", "OTHER, NORMAL, true", ", , true",
        "DELIVERY, ELEVATED, true", "DELIVERY, URGENT, true", "DELIVERY, NORMAL, false"
    })
    @DisplayName("분류가 다르거나 비었거나 · 긴급도가 높거나 · 본문이 단순하지 않으면 3년이다")
    void everythingElseIsADisputeRecord(InquiryCategory category, InquiryUrgency urgency, boolean routine) {
        assertThat(subject(true, category, urgency, AgentTrace.NONE).retentionClass(routine)).isEqualTo(DISPUTE_RECORD);
        assertThat(subject(false, category, urgency, AgentTrace.NONE).retentionClass(routine)).isEqualTo(DISPUTE_RECORD);
    }

    @ParameterizedTest
    @CsvSource({"true, false, false, false", "false, true, false, false", "false, false, true, false", "false, false, false, true"})
    @DisplayName("담당자 · 이관 사유 · 이관 기록 · 상담원 메시지 중 하나만 있어도 3년이다")
    void anyAgentTraceIsADisputeRecord(boolean assigned, boolean handoffReason, boolean handoffRecorded, boolean agentMessaged) {
        var trace = new AgentTrace(assigned, handoffReason, handoffRecorded, agentMessaged);

        assertThat(subject(true, InquiryCategory.SIZE, InquiryUrgency.NORMAL, trace).retentionClass(true)).isEqualTo(DISPUTE_RECORD);
        assertThat(subject(false, InquiryCategory.DELIVERY, InquiryUrgency.NORMAL, trace).retentionClass(true)).isEqualTo(DISPUTE_RECORD);
    }

    @ParameterizedTest
    @EnumSource(ConversationStatus.class)
    @DisplayName("종료 상태이고 종료 기록이 있을 때만 기산점이 있다")
    void endedNeedsBothAStatusAndARecord(ConversationStatus status) {
        assertThat(subject(status, ENDED_AT).ended()).isEqualTo(!status.isOpen());
        assertThat(subject(status, null).ended()).isFalse();
    }

    @Test
    @DisplayName("끝난 시각을 알고 남은 본문이 있어도 보류가 걸려 있으면 지울 수 없다")
    void aHeldConversationIsNeverErasable() {
        for (var status : ConversationStatus.values()) {
            assertThat(subject(status, ENDED_AT, 1, false).erasable()).as("%s", status).isEqualTo(!status.isOpen());
            assertThat(subject(status, ENDED_AT, 1, true).erasable()).as("%s held", status).isFalse();
        }
        assertThat(subject(ConversationStatus.CLOSED, null, 1, false).erasable()).isFalse();
        assertThat(subject(ConversationStatus.CLOSED, ENDED_AT, 0, false).erasable()).isFalse();
    }

    @Test
    @DisplayName("경계와 같은 시각은 아직 만료가 아니고 1마이크로초 앞이면 만료다")
    void theBoundaryItselfIsNotExpired() {
        var cutoffs = cutoffs("2027-01-01T00:00:00Z");
        for (var retentionClass : ConversationRetentionClass.values()) {
            Instant boundary = switch (retentionClass) {
                case DISPUTE_RECORD -> cutoffs.disputeRecord();
                case MEMBER_INQUIRY -> cutoffs.memberInquiry();
                case GUEST_INQUIRY -> cutoffs.guestInquiry();
            };
            assertThat(cutoffs.expired(retentionClass, boundary)).isFalse();
            assertThat(cutoffs.expired(retentionClass, boundary.minusNanos(1_000))).isTrue();
        }
    }

    @Test
    @DisplayName("기간은 서울 달력으로 뺀다 — 윤년이 낀 3년은 1096일이고, 30일은 달과 무관하다")
    void periodsFollowTheSeoulCalendar() {
        var cutoffs = cutoffs("2027-03-01T03:00:00Z");
        assertThat(cutoffs.disputeRecord()).isEqualTo("2024-03-01T03:00:00Z");
        assertThat(cutoffs.memberInquiry()).isEqualTo("2026-03-01T03:00:00Z");
        assertThat(cutoffs.guestInquiry()).isEqualTo("2027-01-30T03:00:00Z");
    }

    /** UTC 로는 아직 2월 28일이지만 서울은 29일이라, UTC 달력으로 빼면 하루가 어긋난다. */
    @Test
    @DisplayName("윤일은 서울 날짜로 판정한다 — 2월 29일의 1년 전은 전해 2월 28일이고, 2월 29일에 끝난 상담은 이듬해 3월 1일에 만료된다")
    void leapDay() {
        assertThat(cutoffs("2028-02-28T16:00:00Z").memberInquiry()).isEqualTo("2027-02-27T16:00:00Z");

        Instant endedOnLeapDay = Instant.parse("2028-02-29T03:00:00Z");
        assertThat(cutoffs("2029-02-28T14:59:59Z").expired(MEMBER_INQUIRY, endedOnLeapDay)).isFalse();
        assertThat(cutoffs("2029-03-01T03:00:00Z").expired(MEMBER_INQUIRY, endedOnLeapDay)).isTrue();
    }

    @Test
    @DisplayName("경계는 마이크로초로 내린다 — DB 시각과 비교할 때 더 늦게 지우는 쪽이다")
    void cutoffsAreFlooredToMicroseconds() {
        assertThat(cutoffs("2027-01-01T00:00:00.123456999Z").memberInquiry()).isEqualTo("2026-01-01T00:00:00.123456Z");
    }

    @Test
    @DisplayName("고정 문구는 언어마다 있고, 저장할 수 있는 본문이며, 문구 그대로일 때만 지운 것으로 본다")
    void erasedContents() {
        for (var locale : ConversationLocale.values()) {
            String content = ErasedMessageContent.forLocale(locale);
            assertThat(content).isNotBlank().hasSizeLessThanOrEqualTo(2_000);
            assertThat(ErasedMessageContent.isErased(content)).isTrue();
            assertThat(ErasedMessageContent.all()).contains(content);
        }
        assertThat(ErasedMessageContent.forLocale(ConversationLocale.KO)).isEqualTo("보존 기간이 지나 삭제된 메시지입니다.");
        assertThat(ErasedMessageContent.forLocale(ConversationLocale.EN)).isEqualTo("This message was deleted after its retention period.");
        assertThat(ErasedMessageContent.isErased("보존 기간이 지나 삭제된 메시지입니다. 왜죠?")).isFalse();
    }

    private static ConversationRetentionCutoffs cutoffs(String now) {
        return ConversationRetentionCutoffs.at(Instant.parse(now), Period.ofYears(3), Period.ofYears(1), Period.ofDays(30));
    }

    private static ConversationRetentionSubject subject(boolean member, InquiryCategory category, InquiryUrgency urgency, AgentTrace agentTrace) {
        return new ConversationRetentionSubject(1, member, ConversationLocale.KO, ConversationStatus.CLOSED, category, urgency, ENDED_AT, agentTrace, 1, false);
    }

    private static ConversationRetentionSubject subject(ConversationStatus status, Instant lastEndedAt) {
        return subject(status, lastEndedAt, 1, false);
    }

    private static ConversationRetentionSubject subject(ConversationStatus status, Instant lastEndedAt, long remainingMessages, boolean held) {
        return new ConversationRetentionSubject(1, true, ConversationLocale.KO, status, InquiryCategory.SIZE, InquiryUrgency.NORMAL, lastEndedAt, AgentTrace.NONE,
            remainingMessages, held);
    }
}
