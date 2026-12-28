package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.application.command.MemberWithdrawnCommand;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationWithdrawalProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 탈퇴 종료의 순서와 실패 처리 — 종료 실패만 올리고, 커밋 뒤 신호 두 가지는 서로를 막지 않는다(#1932). */
@ExtendWith(OutputCaptureExtension.class)
class MemberWithdrawnEventFacadeTest {

    private static final long MEMBER = 1_840_000_000_000_000_001L;
    private static final ConversationInfo CLOSED =
        new ConversationInfo(11L, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.CLOSED, 4);
    private static final ConversationStreamEvent CLOSED_FRAME = ConversationStreamEvent.statusChanged(11L, ConversationStatus.CLOSED, 4);

    private final ConversationWithdrawalProcessor withdrawals = mock(ConversationWithdrawalProcessor.class);
    private final ConversationStreamProcessor streams = mock(ConversationStreamProcessor.class);
    private final MemberWithdrawnEventFacade facade = new MemberWithdrawnEventFacade(withdrawals, streams);
    private final MemberWithdrawnCommand command = new MemberWithdrawnCommand(UUID.randomUUID(), MEMBER);

    @Test
    @DisplayName("종료 → 상태 프레임 → 연결 끊기 순서이고, 로그에는 eventId 와 건수만 남긴다")
    void closesThenSignalsInOrder(CapturedOutput output) {
        when(withdrawals.close(MEMBER)).thenReturn(Optional.of(CLOSED));

        facade.closeConversation(command);

        var order = inOrder(withdrawals, streams);
        order.verify(withdrawals).close(MEMBER);
        order.verify(streams).publishNow(CLOSED_FRAME);
        order.verify(streams).disconnectMember(MEMBER);
        order.verifyNoMoreInteractions();
        assertThat(output.getAll()).contains("eventId=" + command.eventId() + ", count=1").doesNotContain(Long.toString(MEMBER));
    }

    @Test
    @DisplayName("닫은 상담이 없으면 상태 프레임은 없지만 연결은 끊는다")
    void disconnectsEvenWhenNothingWasClosed(CapturedOutput output) {
        when(withdrawals.close(MEMBER)).thenReturn(Optional.empty());

        facade.closeConversation(command);

        verify(streams, never()).publishNow(any());
        verify(streams).disconnectMember(MEMBER);
        assertThat(output.getAll()).contains("eventId=" + command.eventId() + ", count=0");
    }

    @Test
    @DisplayName("상태 프레임이 실패해도 연결을 끊고, 끊기까지 실패해도 예외를 올리지 않는다 — 로그에 원문 · 회원 아이디가 없다")
    void signalFailuresAreIndependentAndOnlyLogged(CapturedOutput output) {
        when(withdrawals.close(MEMBER)).thenReturn(Optional.of(CLOSED));
        doThrow(new IllegalStateException("detail " + MEMBER)).when(streams).publishNow(any());
        doThrow(new IllegalArgumentException("detail " + MEMBER)).when(streams).disconnectMember(MEMBER);

        assertThatCode(() -> facade.closeConversation(command)).doesNotThrowAnyException();

        verify(streams).disconnectMember(MEMBER);
        assertThat(output.getAll())
            .contains("SUPPORT_MEMBER_WITHDRAWN_SIGNAL_FAILED type=STATUS_CHANGED eventId=" + command.eventId() + " error=IllegalStateException")
            .contains("SUPPORT_MEMBER_WITHDRAWN_SIGNAL_FAILED type=MEMBER_DISCONNECT eventId=" + command.eventId() + " error=IllegalArgumentException")
            .doesNotContain(Long.toString(MEMBER));
    }

    @Test
    @DisplayName("종료 실패는 그대로 올리고 신호를 보내지 않는다")
    void closeFailurePropagatesWithoutSignals() {
        when(withdrawals.close(MEMBER)).thenThrow(new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE));

        assertThatThrownBy(() -> facade.closeConversation(command)).isInstanceOf(ConversationException.class);
        verifyNoInteractions(streams);
    }
}
