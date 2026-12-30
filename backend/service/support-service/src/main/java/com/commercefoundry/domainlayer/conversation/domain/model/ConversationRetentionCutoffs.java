package com.commercefoundry.domainlayer.conversation.domain.model;

import java.time.Instant;
import java.time.Period;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/** 한 실행이 쓰는 구분별 만료 경계(#470). 마지막 종료 시각이 경계보다 <b>앞이면</b> 만료다 — 같으면 아직 아니다. */
public record ConversationRetentionCutoffs(Instant disputeRecord, Instant memberInquiry, Instant guestInquiry) {
    private static final ZoneId CALENDAR_ZONE = ZoneId.of("Asia/Seoul");

    public ConversationRetentionCutoffs {
        Objects.requireNonNull(disputeRecord);
        Objects.requireNonNull(memberInquiry);
        Objects.requireNonNull(guestInquiry);
    }

    /** 기간은 서울 달력으로 뺀다 — 윤년 · 달 길이가 달라도 "3년" 이 3년이다. */
    public static ConversationRetentionCutoffs at(Instant now, Period dispute, Period member, Period guest) {
        return new ConversationRetentionCutoffs(cutoff(now, dispute), cutoff(now, member), cutoff(now, guest));
    }

    public boolean expired(ConversationRetentionClass retentionClass, Instant lastEndedAt) {
        Instant cutoff = switch (retentionClass) {
            case DISPUTE_RECORD -> disputeRecord;
            case MEMBER_INQUIRY -> memberInquiry;
            case GUEST_INQUIRY -> guestInquiry;
        };
        return lastEndedAt.isBefore(cutoff);
    }

    /** DB 시각은 마이크로초다. 내림하면 경계가 앞당겨져 더 늦게 지우는 쪽으로만 어긋난다. */
    private static Instant cutoff(Instant now, Period period) {
        return now.atZone(CALENDAR_ZONE).minus(period).toInstant().truncatedTo(ChronoUnit.MICROS);
    }
}
