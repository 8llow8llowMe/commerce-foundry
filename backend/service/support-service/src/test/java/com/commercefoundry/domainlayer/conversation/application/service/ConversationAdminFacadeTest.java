package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.adminaudit.application.model.SupportAdminAuditAction;
import com.commercefoundry.domainlayer.adminaudit.application.service.processor.SupportAdminAuditProcessor;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller.ConversationAdminController;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller.ConversationRetentionHoldAdminController;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationStatusChangeCommand;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.model.ConversationAdminQuery;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationAdminDetailInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationAdminSummaryInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.domainlayer.conversation.application.port.out.SupportAssignmentEligibilityPort;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAdminProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAdminProcessor.AssignmentState;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAssignmentEligibilityProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.audit.AdminAudited;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class ConversationAdminFacadeTest {

    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");
    private static final long ID = 101L;
    private static final long ACTOR = 99L;
    private static final ConversationAdminSummaryInfo WAITING = new ConversationAdminSummaryInfo(ID, ConversationStatus.WAITING_AGENT,
        ConversationLocale.KO, 7L, false, null, HandoffReason.CUSTOMER_REQUEST, NOW, 2, null, null);
    private static final ConversationAdminSummaryInfo TAKEN = new ConversationAdminSummaryInfo(ID, ConversationStatus.HUMAN_ACTIVE,
        ConversationLocale.KO, 7L, false, ACTOR, HandoffReason.CUSTOMER_REQUEST, NOW, 2, null, null);

    private final ConversationAdminProcessor processor = mock(ConversationAdminProcessor.class);
    private final com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor streams =
        mock(com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor.class);
    private final SupportAssignmentEligibilityPort eligibility = mock(SupportAssignmentEligibilityPort.class);
    private final ConversationAdminFacade facade = new ConversationAdminFacade(processor, new ConversationAdminPresenter(),
        new SupportAdminAuditProcessor(), Clock.fixed(NOW, ZoneOffset.UTC), new ConversationAssignmentEligibilityProcessor(eligibility), streams);
    private final Logger logger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
    private ListAppender<ILoggingEvent> audit;

    @BeforeEach
    void attach() {
        audit = new ListAppender<>();
        audit.start();
        logger.addAppender(audit);
        when(processor.get(ID)).thenReturn(new ConversationAdminDetailInfo(TAKEN, List.of(), null));
    }

    @AfterEach
    void detach() {
        logger.detachAppender(audit);
    }

    @Test
    void listDefaultsToWaitingQueueAndMineFiltersByActor() {
        when(processor.list(any(), any(), eq(0), eq(20), any(), any(), any())).thenReturn(new PageImpl<>(List.of(WAITING), PageRequest.of(0, 20), 1));
        var page = facade.list(new ConversationAdminQuery(null, false, 0, 20, null, null, null), ACTOR);
        assertThat(page.contents()).singleElement().satisfies(summary -> {
            assertThat(summary.id()).isEqualTo("101");
            assertThat(summary.status().code()).isEqualTo("WAITING_AGENT");
            assertThat(summary.status().name()).isEqualTo("상담원 대기");
            assertThat(summary.customerType().code()).isEqualTo("CUSTOMER");
            assertThat(summary.memberId()).isEqualTo("7");
            assertThat(summary.assigneeMemberId()).isNull();
            assertThat(summary.handoffReason().code()).isEqualTo("CUSTOMER_REQUEST");
            assertThat(summary.messageCount()).isEqualTo(2);
            assertThat(summary.category()).isNull();
            assertThat(summary.urgency()).isNull();
        });
        verify(processor).list(ConversationStatus.WAITING_AGENT, null, 0, 20, null, null, null);
        facade.list(new ConversationAdminQuery(ConversationStatus.HUMAN_ACTIVE, true, 0, 20, null, null, null), ACTOR);
        verify(processor).list(ConversationStatus.HUMAN_ACTIVE, ACTOR, 0, 20, null, null, null);
    }

    /** 목록 · 상세 · 직전 대화가 같은 요약 모양이다(#222). */
    @Test
    void inquiryFilterReachesTheProcessorAndEverySummaryCarriesBusinessNames() {
        var classified = new ConversationAdminSummaryInfo(ID, ConversationStatus.WAITING_AGENT, ConversationLocale.KO, 7L, false, null,
            HandoffReason.AI_DECISION, NOW, 2, InquiryCategory.EXCHANGE_RETURN, InquiryUrgency.ELEVATED);
        when(processor.list(ConversationStatus.WAITING_AGENT, null, 0, 20, null, InquiryCategory.EXCHANGE_RETURN, InquiryUrgency.ELEVATED))
            .thenReturn(new PageImpl<>(List.of(classified), PageRequest.of(0, 20), 1));
        when(processor.get(ID)).thenReturn(new ConversationAdminDetailInfo(classified, List.of(), classified));

        var listed = facade.list(new ConversationAdminQuery(null, false, 0, 20, null, InquiryCategory.EXCHANGE_RETURN, InquiryUrgency.ELEVATED), ACTOR)
            .contents().getFirst();
        assertThat(listed.category().code()).isEqualTo("EXCHANGE_RETURN");
        assertThat(listed.category().name()).isEqualTo("교환 · 반품");
        assertThat(listed.category().description()).isEqualTo("교환 · 반품 · 환불 문의입니다.");
        assertThat(listed.urgency().code()).isEqualTo("ELEVATED");
        assertThat(listed.urgency().name()).isEqualTo("확인 필요");
        assertThat(listed.urgency().description()).isEqualTo("상담원이 직접 확인해야 하는 문의입니다.");
        assertThat(facade.get(ID).conversation()).isEqualTo(listed);
        assertThat(facade.get(ID).previousConversation()).isEqualTo(listed);
    }

    @Test
    void assignRetriesOptimisticConflictsInFreshAttemptsAndAuditsOnce() {
        when(processor.assign(ID, ACTOR, NOW)).thenThrow(conflict()).thenThrow(conflict()).thenReturn(TAKEN);
        var detail = facade.assign(ID, ACTOR);
        assertThat(detail.conversation().assigneeMemberId()).isEqualTo("99");
        verify(processor, times(3)).assign(ID, ACTOR, NOW);
        assertAudit(SupportAdminAuditAction.CONVERSATION_ASSIGN, "SUCCESS");
    }

    @Test
    void assignGivesUpAfterThreeConflictsAndLosersAreNotRetried() {
        when(processor.assign(ID, ACTOR, NOW)).thenThrow(conflict());
        assertThatThrownBy(() -> facade.assign(ID, ACTOR)).isInstanceOfSatisfying(ConversationException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.CONCURRENTLY_CHANGED));
        verify(processor, times(ConversationAdminFacade.MAX_ATTEMPTS)).assign(ID, ACTOR, NOW);
        assertAudit(SupportAdminAuditAction.CONVERSATION_ASSIGN, "FAILURE");

        audit.list.clear();
        ConversationException taken = new ConversationException(ConversationErrorCode.ALREADY_TAKEN);
        when(processor.assign(ID + 1, ACTOR, NOW)).thenThrow(taken);
        assertThatThrownBy(() -> facade.assign(ID + 1, ACTOR)).isSameAs(taken);
        verify(processor, times(1)).assign(ID + 1, ACTOR, NOW);
        verify(processor, never()).get(ID + 1);
        assertThat(audit.list).singleElement().satisfies(event -> assertThat(event.getFormattedMessage()).isEqualTo(
            "action=CONVERSATION_ASSIGN actorMemberId=99 target=conversation:102 result=FAILURE"));
    }

    @Test
    void designatedAssignmentReusesItsOriginalStateAndChecksEligibilityOnce() {
        var expected = new AssignmentState(ConversationStatus.WAITING_AGENT, null, NOW);
        when(processor.assignmentState(ID)).thenReturn(expected);
        when(eligibility.isEligible(ACTOR)).thenReturn(true);
        when(processor.assignTo(ID, ACTOR, ACTOR + 1, expected, NOW)).thenThrow(conflict()).thenReturn(TAKEN);

        assertThat(facade.assignTo(ID, ACTOR, ACTOR + 1).conversation().assigneeMemberId()).isEqualTo("99");

        verify(processor).assignmentState(ID);
        verify(eligibility).isEligible(ACTOR);
        verify(processor, times(2)).assignTo(ID, ACTOR, ACTOR + 1, expected, NOW);
        assertThat(audit.list).singleElement()
            .satisfies(event -> assertThat(event.getFormattedMessage()).contains("action=CONVERSATION_ASSIGN", "result=SUCCESS"));
    }

    @Test
    void ineligibleTargetFailsBeforeWritingAndAuditsOnce() {
        when(processor.assignmentState(ID)).thenReturn(new AssignmentState(ConversationStatus.WAITING_AGENT, null, NOW));
        assertThatThrownBy(() -> facade.assignTo(ID, ACTOR + 1, ACTOR)).isInstanceOfSatisfying(ConversationException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.ASSIGNEE_INELIGIBLE));

        verify(processor, never()).assignTo(anyLong(), anyLong(), anyLong(), any(), any());
        assertAudit(SupportAdminAuditAction.CONVERSATION_ASSIGN, "FAILURE");
    }

    @Test
    void statusChangeUsesServerClockAndAuthenticatedActor() {
        when(processor.changeStatus(anyLong(), any(), anyLong(), any())).thenReturn(Optional.of(TAKEN));
        facade.changeStatus(ID, new ConversationStatusChangeCommand(ConversationStatus.RESOLVED), ACTOR);
        verify(processor).changeStatus(ID, ConversationStatus.RESOLVED, ACTOR, NOW);
        assertAudit(SupportAdminAuditAction.CONVERSATION_STATUS_CHANGE, "SUCCESS");

        audit.list.clear();
        when(processor.changeStatus(anyLong(), any(), anyLong(), any())).thenThrow(new ConversationException(ConversationErrorCode.TRANSITION_NOT_ALLOWED));
        assertThatThrownBy(() -> facade.changeStatus(ID, new ConversationStatusChangeCommand(ConversationStatus.CLOSED), ACTOR)).isInstanceOf(ConversationException.class);
        assertAudit(SupportAdminAuditAction.CONVERSATION_STATUS_CHANGE, "FAILURE");
    }

    @Test
    void statusRetryAfterAnotherTransactionResolvedDoesNotPublishAgain() {
        var target = ConversationStatus.RESOLVED;
        var current = new ConversationAdminSummaryInfo(ID, target, ConversationLocale.KO, 7L, false, ACTOR, HandoffReason.CUSTOMER_REQUEST, NOW, 2, null, null);
        when(processor.get(ID)).thenReturn(new ConversationAdminDetailInfo(current, List.of(), null));
        when(processor.changeStatus(ID, target, ACTOR, NOW)).thenThrow(conflict()).thenReturn(Optional.empty());

        assertThat(facade.changeStatus(ID, new ConversationStatusChangeCommand(target), ACTOR).conversation().status().code())
            .isEqualTo("RESOLVED");
        verify(processor, times(2)).changeStatus(ID, target, ACTOR, NOW);
        verifyNoInteractions(streams);
        assertAudit(SupportAdminAuditAction.CONVERSATION_STATUS_CHANGE, "SUCCESS");
    }

    @Test
    void agentMessageAuditsEachSendWithoutBodyAndIsNotRetried() {
        String key = "12345678-1234-1234-1234-123456789abc";
        when(processor.sendMessage(ID, ACTOR, key, "Private body")).thenReturn(new MessageInfo(500L, ID, 3, MessageAuthorType.AGENT,
            MessageStatus.COMPLETED, "Private body"));
        var sent = facade.sendMessage(ID, key, "Private body", ACTOR);
        assertThat(sent.authorType().code()).isEqualTo("AGENT");
        assertThat(sent.toString()).doesNotContain("Private body");
        assertAudit(SupportAdminAuditAction.CONVERSATION_MESSAGE_SEND, "SUCCESS");
        assertThat(audit.list.getFirst().getFormattedMessage()).doesNotContain("Private");

        audit.list.clear();
        when(processor.sendMessage(ID, ACTOR, key, "again")).thenThrow(conflict());
        assertThatThrownBy(() -> facade.sendMessage(ID, key, "again", ACTOR)).isInstanceOf(ConversationException.class);
        verify(processor, times(1)).sendMessage(ID, ACTOR, key, "again");
        assertAudit(SupportAdminAuditAction.CONVERSATION_MESSAGE_SEND, "FAILURE");
    }

    @Test
    void controllerDeclarationsMatchConversationAuditActions() {
        var declarations = Stream.of(ConversationAdminController.class, ConversationRetentionHoldAdminController.class)
            .flatMap(controller -> Arrays.stream(controller.getDeclaredMethods()))
            .map(method -> method.getAnnotation(AdminAudited.class)).filter(annotation -> annotation != null).map(AdminAudited::action).toList();
        assertThat(declarations).containsExactlyInAnyOrderElementsOf(Arrays.stream(SupportAdminAuditAction.values())
            .filter(action -> action.name().startsWith("CONVERSATION_")).map(Enum::name).toList());
    }

    private void assertAudit(SupportAdminAuditAction action, String result) {
        assertThat(audit.list).singleElement().satisfies(event -> assertThat(event.getFormattedMessage()).isEqualTo(
            "action=" + action + " actorMemberId=99 target=conversation:101 result=" + result));
    }

    private static ConversationException conflict() {
        return new ConversationException(ConversationErrorCode.CONCURRENTLY_CHANGED);
    }
}
