package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.presenter.ConversationWebPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationStreamSnapshotInfo;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffNoticeProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import com.commercefoundry.global.properties.SupportBusinessHoursProperties;
import com.commercefoundry.global.properties.SupportStreamProperties;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

/** 스트림 티켓은 소유 확인을 통과한 대화에만 나간다 — 비회원은 자격 토큰으로 찾은 세션이 그 대화의 주인이어야 한다. */
class ConversationStreamFacadeTest {

    private static final long CONVERSATION = 11L;
    private static final String GUEST_TOKEN = "guest-token-placeholder";

    private final ConversationProcessor conversations = mock(ConversationProcessor.class);
    private final ConversationStreamProcessor streams = mock(ConversationStreamProcessor.class);
    private final GuestSessionProcessor guests = mock(GuestSessionProcessor.class);
    // 합성 일정(UTC 매일 09:00-18:00), 시계는 영업시간 밖 20:00 — 실제 쇼핑몰 영업시간이 아니다
    private final ConversationHandoffNoticeProcessor notices = new ConversationHandoffNoticeProcessor(
        new SupportBusinessHoursProperties(true, "UTC", everyDay("09:00-18:00"), null, null), Clock.fixed(Instant.parse("2026-12-16T20:00:00Z"), ZoneOffset.UTC));
    private final ConversationStreamFacade facade = new ConversationStreamFacade(conversations, streams, notices, guests, new ConversationWebPresenter(),
        mock(PlatformTransactionManager.class), new SupportStreamProperties(null, null, null, null, null, null, null));

    @Test
    void memberTicketCarriesMemberGrantAfterOwnershipCheck() {
        when(streams.issue(any())).thenReturn("ticket");

        var issued = facade.issueTicket(CONVERSATION, 7L, null);

        verify(conversations).getForMember(CONVERSATION, 7L);
        verify(streams).issue(ConversationStreamGrant.member(CONVERSATION, 7L));
        verify(guests, never()).resolveForUpdate(anyString());
        assertThat(issued.ticket()).isEqualTo("ticket");
        assertThat(issued.path()).isEqualTo("/ws/v1/support");
        assertThat(issued.expiresInSeconds()).isEqualTo(60);
    }

    @Test
    void guestTicketCarriesGuestSessionAndItsExpiry() {
        Instant expires = Instant.parse("2026-11-30T00:00:00Z");
        GuestSessionIdentity guest = new GuestSessionIdentity(55L, expires);
        when(guests.resolveForUpdate(GUEST_TOKEN)).thenReturn(guest);
        when(streams.issue(any())).thenReturn("ticket");

        facade.issueTicket(CONVERSATION, null, GUEST_TOKEN);

        verify(conversations).getForGuest(CONVERSATION, guest);
        verify(streams).issue(ConversationStreamGrant.guest(CONVERSATION, 55L, expires));
    }

    @Test
    void noTicketForConversationTheCallerDoesNotOwn() {
        GuestSessionIdentity other = new GuestSessionIdentity(56L, Instant.parse("2026-11-30T00:00:00Z"));
        when(guests.resolveForUpdate(GUEST_TOKEN)).thenReturn(other);
        when(conversations.getForGuest(CONVERSATION, other)).thenThrow(new ConversationException(ConversationErrorCode.NOT_FOUND));
        when(conversations.getForMember(CONVERSATION, 8L)).thenThrow(new ConversationException(ConversationErrorCode.NOT_FOUND));

        assertThatThrownBy(() -> facade.issueTicket(CONVERSATION, null, GUEST_TOKEN)).isInstanceOf(ConversationException.class);
        assertThatThrownBy(() -> facade.issueTicket(CONVERSATION, 8L, null)).isInstanceOf(ConversationException.class);
        verify(streams, never()).issue(any());
    }

    /** 재구독 snapshot 의 대화 상태는 REST 상세와 같은 모양이다 — 상담원 대기면 영업시간 안내가 같이 나간다(#471). */
    @Test
    void snapshotCarriesTheHandoffNoticeOnlyForWaitingConversations() {
        var grant = ConversationStreamGrant.member(CONVERSATION, 7L);
        when(streams.snapshot(grant, 0)).thenReturn(snapshotInfo(ConversationStatus.WAITING_AGENT), snapshotInfo(ConversationStatus.HUMAN_ACTIVE));

        var waiting = facade.snapshot(grant, 0).conversation();
        assertThat(waiting.handoffNotice()).isNotNull();
        assertThat(waiting.handoffNotice().code().code()).isEqualTo("RECEIVED_OUTSIDE_HOURS");
        assertThat(waiting.handoffNotice().nextOpenAt()).isEqualTo(Instant.parse("2026-12-17T09:00:00Z"));
        assertThat(facade.snapshot(grant, 0).conversation().handoffNotice()).isNull();
    }

    private static ConversationStreamSnapshotInfo snapshotInfo(ConversationStatus status) {
        return new ConversationStreamSnapshotInfo(new ConversationInfo(CONVERSATION, ConversationLocale.KO, ConversationChannel.WEB, status, 0), List.of(), false);
    }

    private static Map<DayOfWeek, String> everyDay(String windows) {
        Map<DayOfWeek, String> weekly = new EnumMap<>(DayOfWeek.class);
        for (DayOfWeek day : DayOfWeek.values()) {
            weekly.put(day, windows);
        }
        return weekly;
    }
}
