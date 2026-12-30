package com.commercefoundry.domainlayer.conversation.application.service;

import static com.commercefoundry.domainlayer.adminaudit.application.model.SupportAdminAuditAction.CONVERSATION_RETENTION_HOLD_PLACE;
import static com.commercefoundry.domainlayer.adminaudit.application.model.SupportAdminAuditAction.CONVERSATION_RETENTION_HOLD_RELEASE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason.CUSTOMER_DISPUTE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason.LEGAL_REQUEST;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason.PLACED_BY_MISTAKE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason.REASON_ENDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.adminaudit.application.model.SupportAdminAuditAction;
import com.commercefoundry.domainlayer.adminaudit.application.service.processor.SupportAdminAuditProcessor;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationRetentionHoldAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRetentionHoldRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.MessageRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRetentionHoldProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold.Release;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.audit.AdminAuditLog;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** 대화별 보존 보류 어드민 유스케이스(#470) — 판정 순서 · 재요청 · 충돌 · 감사. 저장소 포트만 가짜다. */
class ConversationRetentionHoldAdminFacadeTest {

    private static final Instant NOW = Instant.parse("2026-12-30T03:00:00Z");
    private static final long CONVERSATION = 101L;
    private static final long ACTOR = 99L;
    private static final long HOLD = 301L;

    private final ConversationRepositoryPort conversations = mock(ConversationRepositoryPort.class);
    private final ConversationRetentionHoldRepositoryPort holds = mock(ConversationRetentionHoldRepositoryPort.class);
    private final MessageRepositoryPort messages = mock(MessageRepositoryPort.class);
    private final SnowflakeIdGenerator ids = mock(SnowflakeIdGenerator.class);
    private final ConversationRetentionHoldAdminFacade facade = new ConversationRetentionHoldAdminFacade(
        new ConversationRetentionHoldProcessor(conversations, holds, messages, ids, Clock.fixed(NOW, ZoneOffset.UTC)),
        new ConversationRetentionHoldAdminPresenter(), new SupportAdminAuditProcessor());
    private final List<ConversationRetentionHold> stored = new ArrayList<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
    private ListAppender<ILoggingEvent> audit;

    @BeforeEach
    void stubs() {
        audit = new ListAppender<>();
        audit.start();
        logger.addAppender(audit);
        var conversation = Optional.of(Conversation.create(CONVERSATION, 7L, null, ConversationLocale.KO));
        when(conversations.findById(CONVERSATION)).thenReturn(conversation);
        when(conversations.findByIdForUpdateWaiting(CONVERSATION)).thenReturn(conversation);
        when(ids.generateId()).thenReturn(HOLD);
        when(holds.findByConversationId(CONVERSATION)).thenAnswer(call ->
            stored.stream().sorted(Comparator.comparingLong(ConversationRetentionHold::id).reversed()).toList());
        when(holds.saveAndFlush(any())).thenAnswer(call -> {
            ConversationRetentionHold hold = call.getArgument(0);
            stored.removeIf(row -> row.id() == hold.id());
            stored.add(hold);
            return hold;
        });
    }

    @AfterEach
    void detach() {
        logger.detachAppender(audit);
    }

    @Test
    @DisplayName("걸 때는 대화를 잠근 뒤에 보류를 읽고, 저장한 뒤에 지운 본문이 있는지 본다")
    void placesUnderTheConversationLock() {
        when(messages.existsErasedContent(CONVERSATION)).thenReturn(true);

        var result = facade.place(CONVERSATION, CUSTOMER_DISPUTE, ACTOR);

        assertThat(result.created()).isTrue();
        assertThat(result.holds().conversationId()).isEqualTo("101");
        assertThat(result.holds().contentErased()).isTrue();
        assertThat(result.holds().activeHold()).isEqualTo(result.holds().holds().getFirst()).satisfies(hold -> {
            assertThat(hold.holdId()).isEqualTo("301");
            assertThat(hold.reason().code()).isEqualTo("CUSTOMER_DISPUTE");
            assertThat(hold.reason().name()).isEqualTo("고객 분쟁");
            assertThat(hold.placedByMemberId()).isEqualTo("99");
            assertThat(hold.placedAt()).isEqualTo(NOW);
            assertThat(hold.release()).isNull();
        });
        var order = inOrder(conversations, holds, messages);
        order.verify(conversations).findByIdForUpdateWaiting(CONVERSATION);
        order.verify(holds).findByConversationId(CONVERSATION);
        order.verify(holds).saveAndFlush(any());
        order.verify(messages).existsErasedContent(CONVERSATION);
        verify(conversations, never()).saveAndFlush(any());
        assertAudit(CONVERSATION_RETENTION_HOLD_PLACE, "SUCCESS");
    }

    @Test
    @DisplayName("같은 사유로 다시 걸면 처음 보류를 그대로 돌려주고, 다른 사유면 SUPPORT_032 다")
    void placingAgain() {
        stored.add(active(300, LEGAL_REQUEST));

        var again = facade.place(CONVERSATION, LEGAL_REQUEST, ACTOR);

        assertThat(again.created()).isFalse();
        assertThat(again.holds().activeHold().holdId()).isEqualTo("300");
        assertThat(again.holds().activeHold().placedByMemberId()).isEqualTo("98");
        assertAudit(CONVERSATION_RETENTION_HOLD_PLACE, "SUCCESS");

        assertRejected(() -> facade.place(CONVERSATION, CUSTOMER_DISPUTE, ACTOR), ConversationErrorCode.RETENTION_HOLD_CONFLICT);
        assertAudit(CONVERSATION_RETENTION_HOLD_PLACE, "FAILURE");
        verify(holds, never()).saveAndFlush(any());
        verifyNoInteractions(ids);
    }

    @Test
    @DisplayName("풀었던 대화에 다시 걸면 새 보류가 생기고 지난 보류는 이력에 남는다")
    void placingAfterARelease() {
        stored.add(released(300, REASON_ENDED));

        var result = facade.place(CONVERSATION, CUSTOMER_DISPUTE, ACTOR);

        assertThat(result.created()).isTrue();
        assertThat(result.holds().activeHold().holdId()).isEqualTo("301");
        assertThat(result.holds().holds()).extracting("holdId").containsExactly("301", "300");
    }

    @Test
    @DisplayName("풀면 걸린 보류가 없어지고 누가 · 언제 · 왜 풀었는지 남는다")
    void releases() {
        stored.add(active(300, LEGAL_REQUEST));

        var result = facade.release(CONVERSATION, 300, REASON_ENDED, ACTOR);

        assertThat(result.activeHold()).isNull();
        assertThat(result.holds()).singleElement().satisfies(hold -> {
            assertThat(hold.reason().code()).isEqualTo("LEGAL_REQUEST");
            assertThat(hold.placedByMemberId()).isEqualTo("98");
            assertThat(hold.release().reason().code()).isEqualTo("REASON_ENDED");
            assertThat(hold.release().releasedByMemberId()).isEqualTo("99");
            assertThat(hold.release().releasedAt()).isEqualTo(NOW);
        });
        var order = inOrder(conversations, holds);
        order.verify(conversations).findByIdForUpdateWaiting(CONVERSATION);
        order.verify(holds).findByConversationId(CONVERSATION);
        order.verify(holds).saveAndFlush(any());
        assertAudit(CONVERSATION_RETENTION_HOLD_RELEASE, "SUCCESS");
    }

    @Test
    @DisplayName("같은 사유로 이미 풀었으면 첫 기록을 그대로 돌려주고, 다른 사유면 SUPPORT_032 다 — 그 뒤에 새로 건 보류는 건드리지 않는다")
    void releasingAgain() {
        stored.add(released(300, REASON_ENDED));
        stored.add(active(302, CUSTOMER_DISPUTE));

        var again = facade.release(CONVERSATION, 300, REASON_ENDED, ACTOR);

        assertThat(again.activeHold().holdId()).isEqualTo("302");
        assertThat(again.holds().getLast().release().releasedByMemberId()).isEqualTo("97");
        assertAudit(CONVERSATION_RETENTION_HOLD_RELEASE, "SUCCESS");

        assertRejected(() -> facade.release(CONVERSATION, 300, PLACED_BY_MISTAKE, ACTOR), ConversationErrorCode.RETENTION_HOLD_CONFLICT);
        assertAudit(CONVERSATION_RETENTION_HOLD_RELEASE, "FAILURE");
        verify(holds, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("그 대화의 보류가 아니면 SUPPORT_033, 대화가 없으면 보류를 읽지 않고 SUPPORT_010 이다")
    void unknownHoldOrConversation() {
        assertRejected(() -> facade.release(CONVERSATION, 999, REASON_ENDED, ACTOR), ConversationErrorCode.RETENTION_HOLD_NOT_FOUND);
        assertAudit(CONVERSATION_RETENTION_HOLD_RELEASE, "FAILURE");

        when(conversations.findById(CONVERSATION)).thenReturn(Optional.empty());
        when(conversations.findByIdForUpdateWaiting(CONVERSATION)).thenReturn(Optional.empty());
        clearInvocations(holds);
        assertRejected(() -> facade.get(CONVERSATION), ConversationErrorCode.NOT_FOUND);
        assertThat(audit.list).as("조회는 감사하지 않는다").isEmpty();
        assertRejected(() -> facade.place(CONVERSATION, CUSTOMER_DISPUTE, ACTOR), ConversationErrorCode.NOT_FOUND);
        assertAudit(CONVERSATION_RETENTION_HOLD_PLACE, "FAILURE");
        assertRejected(() -> facade.release(CONVERSATION, HOLD, REASON_ENDED, ACTOR), ConversationErrorCode.NOT_FOUND);
        assertAudit(CONVERSATION_RETENTION_HOLD_RELEASE, "FAILURE");
        verifyNoInteractions(holds, messages);
    }

    @Test
    @DisplayName("조회는 대화를 잠그지 않는다")
    void readsWithoutLocking() {
        stored.add(active(300, LEGAL_REQUEST));

        assertThat(facade.get(CONVERSATION).activeHold().holdId()).isEqualTo("300");

        verify(conversations, never()).findByIdForUpdateWaiting(anyLong());
        assertThat(audit.list).isEmpty();
    }

    private static ConversationRetentionHold active(long id, ConversationRetentionHoldReason reason) {
        return new ConversationRetentionHold(id, CONVERSATION, reason, 98, NOW.minusSeconds(60), null, 0L);
    }

    private static ConversationRetentionHold released(long id, ConversationRetentionHoldReleaseReason reason) {
        return new ConversationRetentionHold(id, CONVERSATION, LEGAL_REQUEST, 98, NOW.minusSeconds(60), new Release(reason, 97, NOW.minusSeconds(30)), 1L);
    }

    private static void assertRejected(ThrowingCallable request, ConversationErrorCode code) {
        assertThatExceptionOfType(ConversationException.class).isThrownBy(request)
            .satisfies(exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    /** 사유를 싣지 않은 한 줄이 전부다. */
    private void assertAudit(SupportAdminAuditAction action, String result) {
        assertThat(audit.list).singleElement().satisfies(event -> assertThat(event.getFormattedMessage()).isEqualTo(
            "action=" + action + " actorMemberId=99 target=conversation:101 result=" + result));
        audit.list.clear();
    }
}
