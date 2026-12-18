package com.commercefoundry.domainlayer.notification.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.CsHandoffAlertEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.CsHandoffAlertWindowEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.NotificationEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.CsHandoffAlertRepository;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.CsHandoffAlertWindowRepository;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.NotificationRepository;
import com.commercefoundry.domainlayer.notification.application.command.ConversationHandoffAlertCommand;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.ConversationHandoffAlertProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.CsHandoffReminderProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 상담원 이관 알림(#471-B2)의 중복 방지 · 재이관 억제 · 원자성과 장기 미수락 재알림(#471 PR-2b)의 간격 판정을 H2 · PostgreSQL 에서 같이 본다.
 * 수신자 자격 조회는 포트 대역으로 검증한다.
 */
abstract class CsHandoffAlertPersistenceContract {
    static final Instant NOW = Instant.parse("2026-11-29T01:00:00Z");
    static final Duration WINDOW = Duration.ofMinutes(10);
    static final List<Long> RECIPIENTS = List.of(7L, 8L);
    static final long CONVERSATION = 1001L;
    static final Duration INTERVAL = Duration.ofMinutes(30);

    @Autowired ConversationHandoffAlertProcessor processor;
    @Autowired CsHandoffReminderProcessor reminders;
    @Autowired NotificationRecipientPort recipients;
    @Autowired CsHandoffAlertRepository alerts;
    @Autowired CsHandoffAlertWindowRepository windows;
    @Autowired NotificationRepository notifications;
    @Autowired PlatformTransactionManager manager;
    TransactionTemplate tx;

    @TestConfiguration
    static class Config {
        @Bean SnowflakeIdGenerator csHandoffIds() { return new SnowflakeIdGenerator(1, 6); }
        @Bean NotificationRecipientPort csHandoffRecipients() { return mock(NotificationRecipientPort.class); }
    }

    @BeforeEach
    void clean() {
        tx = new TransactionTemplate(manager);
        tx.executeWithoutResult(status -> {
            notifications.deleteAllInBatch();
            alerts.deleteAllInBatch();
            windows.deleteAllInBatch();
        });
    }

    List<Notification> record(long conversationId, long handoffId, Instant now) {
        return record(new ConversationHandoffAlertCommand(conversationId, handoffId, now.minusSeconds(1)), now);
    }

    List<Notification> record(ConversationHandoffAlertCommand command, Instant now) {
        return processor.record(command, RECIPIENTS, now, WINDOW);
    }

    List<Notification> remind(long conversationId, Instant now) {
        return reminders.remind(conversationId, RECIPIENTS, now, INTERVAL);
    }

    static Tuple handoffDecision(ConversationHandoffAlertCommand command, boolean notified) {
        return tuple(command.handoffId(), command.conversationId(), command.requestedAt(), notified);
    }

    void assertStoredHandoffs(Tuple... decisions) {
        assertThat(alerts.findAll())
            .extracting(CsHandoffAlertEntity::getHandoffId, CsHandoffAlertEntity::getConversationId,
                CsHandoffAlertEntity::getRequestedAt, CsHandoffAlertEntity::isNotified)
            .containsExactlyInAnyOrder(decisions);
    }

    void assertStoredNotifications(List<Notification> published) {
        assertThat(notifications.findAll())
            .extracting(NotificationEntity::getId, NotificationEntity::getRecipientMemberId)
            .containsExactlyInAnyOrderElementsOf(published.stream().map(notification -> tuple(notification.id(), notification.recipientMemberId())).toList());
    }

    void assertLastNotifiedAt(Instant expected) {
        assertThat(windows.findById(CONVERSATION)).get().extracting(CsHandoffAlertWindowEntity::getLastNotifiedAt).isEqualTo(expected);
    }

    @Test
    void firstHandoffNotifiesEveryRecipientOnceAndReplaysAreIgnored() {
        when(recipients.findAllActiveAdminIds(AdminPermission.CS_READ)).thenReturn(RECIPIENTS);
        var saved = processor.record(new ConversationHandoffAlertCommand(CONVERSATION, 1, NOW.minusSeconds(1)), processor.recipients(), NOW, WINDOW);
        verify(recipients).findAllActiveAdminIds(AdminPermission.CS_READ);
        verifyNoMoreInteractions(recipients);
        assertThat(saved).hasSize(2).allSatisfy(notification -> {
            assertThat(notification.kind()).isEqualTo(NotificationKind.CS_HANDOFF);
            assertThat(notification.severity()).isEqualTo(NotificationSeverity.WARNING);
            assertThat(notification.title()).isEqualTo("상담원 연결을 기다리는 문의가 있습니다");
            assertThat(notification.linkPath()).isEqualTo("/admin/support/conversations/" + CONVERSATION);
            assertThat(notification.sourceType()).isEqualTo("CS_HANDOFF");
        });
        assertThat(saved).extracting(Notification::recipientMemberId).containsExactlyInAnyOrderElementsOf(RECIPIENTS);

        // 같은 이벤트의 재전달 · 재발행: 알림 없음
        assertThat(record(CONVERSATION, 1, NOW.plusSeconds(1))).isEmpty();
        assertThat(notifications.count()).isEqualTo(2);
        assertThat(alerts.findById(1L)).get().satisfies(row -> {
            assertThat(row.isNotified()).isTrue();
            assertThat(row.getConversationId()).isEqualTo(CONVERSATION);
            assertThat(row.getRequestedAt()).isEqualTo(NOW.minusSeconds(1));
        });
    }

    @Test
    void reHandoffWithinTheWindowIsRecordedWithoutNotifying() {
        record(CONVERSATION, 1, NOW);
        assertThat(record(CONVERSATION, 2, NOW.plus(WINDOW).minusSeconds(1))).isEmpty();
        assertThat(alerts.findById(2L)).get().satisfies(row -> assertThat(row.isNotified()).isFalse());
        assertThat(notifications.count()).isEqualTo(2);

        // 억제된 회차는 창을 늘리지 않는다 — 첫 알림에서 창이 지나면 다시 알린다
        assertThat(record(CONVERSATION, 3, NOW.plus(WINDOW))).hasSize(2);
        assertThat(notifications.count()).isEqualTo(4);

        // 다른 대화는 따로 센다
        assertThat(record(CONVERSATION + 1, 4, NOW.plus(WINDOW))).hasSize(2);
    }

    @Test
    void suppressedHandoffStaysSuppressedWhenReplayedAfterTheWindowExpires() {
        Instant insideWindow = NOW.plus(WINDOW).minusSeconds(1);
        Instant afterExpiry = NOW.plus(WINDOW).plusSeconds(1);
        var first = new ConversationHandoffAlertCommand(CONVERSATION, 1, NOW.minusSeconds(1));
        var suppressed = new ConversationHandoffAlertCommand(CONVERSATION, 2, insideWindow.minusSeconds(1));
        var fresh = new ConversationHandoffAlertCommand(CONVERSATION, 3, afterExpiry.minusSeconds(1));
        var firstDecision = handoffDecision(first, true);
        var suppressedDecision = handoffDecision(suppressed, false);

        var firstPublished = record(first, NOW);
        assertThat(firstPublished).extracting(Notification::recipientMemberId).containsExactlyInAnyOrderElementsOf(RECIPIENTS);
        assertThat(record(suppressed, insideWindow)).isEmpty();
        assertStoredHandoffs(firstDecision, suppressedDecision);
        assertStoredNotifications(firstPublished);
        assertLastNotifiedAt(NOW);

        assertThat(record(suppressed, afterExpiry)).isEmpty();
        assertStoredHandoffs(firstDecision, suppressedDecision);
        assertStoredNotifications(firstPublished);
        assertLastNotifiedAt(NOW);

        var freshPublished = record(fresh, afterExpiry);
        assertThat(freshPublished).extracting(Notification::recipientMemberId).containsExactlyInAnyOrderElementsOf(RECIPIENTS);
        var bothPublications = Stream.concat(firstPublished.stream(), freshPublished.stream()).toList();
        var freshDecision = handoffDecision(fresh, true);
        assertStoredHandoffs(firstDecision, suppressedDecision, freshDecision);
        assertStoredNotifications(bothPublications);
        assertLastNotifiedAt(afterExpiry);

        Instant afterRenewedExpiry = afterExpiry.plus(WINDOW).plusSeconds(1);
        assertThat(record(suppressed, afterRenewedExpiry)).isEmpty();
        assertThat(record(fresh, afterRenewedExpiry)).isEmpty();
        assertStoredHandoffs(firstDecision, suppressedDecision, freshDecision);
        assertStoredNotifications(bothPublications);
        assertLastNotifiedAt(afterExpiry);
    }

    @Test
    void failureAfterRecordingRollsBackDecisionHandoffAndNotificationsTogether() {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            record(CONVERSATION, 1, NOW);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(alerts.count()).isZero();
        assertThat(windows.count()).isZero();
        assertThat(notifications.count()).isZero();
        // 다시 받으면 처음처럼 알린다
        assertThat(record(CONVERSATION, 1, NOW)).hasSize(2);
    }

    @Test
    void invalidRecipientsAreRejectedBeforeAnyWrite() {
        assertThatThrownBy(() -> processor.record(new ConversationHandoffAlertCommand(CONVERSATION, 1, NOW), List.of(), NOW, WINDOW))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(alerts.count()).isZero();
        assertThat(windows.count()).isZero();
    }

    /** 재알림은 이관 알림과 같은 억제 기록을 쓴다 — 마지막 알림 뒤 간격이 지나야 알리고, 다음 주기가 간격 안이면 알리지 않는다. */
    @Test
    void reminderWaitsAnIntervalAfterTheLastAlertAndNotifiesOncePerInterval() {
        record(CONVERSATION, 1, NOW);
        assertThat(remind(CONVERSATION, NOW.plus(INTERVAL).minusSeconds(1))).isEmpty();
        assertLastNotifiedAt(NOW);

        Instant due = NOW.plus(INTERVAL);
        var reminded = remind(CONVERSATION, due);
        assertThat(reminded).hasSize(RECIPIENTS.size()).allSatisfy(notification -> {
            assertThat(notification.kind()).isEqualTo(NotificationKind.CS_HANDOFF);
            assertThat(notification.severity()).isEqualTo(NotificationSeverity.WARNING);
            assertThat(notification.title()).isEqualTo("상담원 연결을 오래 기다리는 문의가 있습니다");
            assertThat(notification.linkPath()).isEqualTo("/admin/support/conversations/" + CONVERSATION);
            assertThat(notification.sourceType()).isEqualTo("CS_HANDOFF_REMINDER");
        });
        assertThat(reminded).extracting(Notification::recipientMemberId).containsExactlyInAnyOrderElementsOf(RECIPIENTS);
        assertLastNotifiedAt(due);

        // 다음 주기(5분 뒤)는 간격 안이라 알리지 않는다
        assertThat(remind(CONVERSATION, due.plus(Duration.ofMinutes(5)))).isEmpty();
        assertThat(notifications.count()).isEqualTo(2L * RECIPIENTS.size());
        assertThat(remind(CONVERSATION, due.plus(INTERVAL))).hasSize(RECIPIENTS.size());
    }

    /** 처음 보는 대화(이관 알림이 꺼져 있었거나 유실)는 바로 알리고 억제 행을 만든다 — 그 뒤의 새 이관은 억제 창 안이면 기록만 한다. */
    @Test
    void reminderOfAnUnseenConversationStartsTheWindowForLaterHandoffs() {
        assertThat(remind(CONVERSATION, NOW)).hasSize(RECIPIENTS.size());
        assertLastNotifiedAt(NOW);

        var handoff = new ConversationHandoffAlertCommand(CONVERSATION, 1, NOW.plusSeconds(30));
        assertThat(record(handoff, NOW.plus(WINDOW).minusSeconds(1))).isEmpty();
        assertStoredHandoffs(handoffDecision(handoff, false));
    }

    @Test
    void reminderDeduplicatesRecipientsAndRejectsInvalidOnesBeforeAnyWrite() {
        assertThat(reminders.remind(CONVERSATION, List.of(7L, 8L, 7L), NOW, INTERVAL)).extracting(Notification::recipientMemberId).containsExactly(7L, 8L);

        assertThatThrownBy(() -> reminders.remind(CONVERSATION + 1, List.of(), NOW, INTERVAL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reminders.remind(CONVERSATION + 1, List.of(7L, 0L), NOW, INTERVAL)).isInstanceOf(IllegalArgumentException.class);
        assertThat(windows.findById(CONVERSATION + 1)).isEmpty();
        assertThat(notifications.count()).isEqualTo(2);
    }

    @Test
    void reminderFailureAfterClaimRollsBackTheWindowAndNotifications() {
        record(CONVERSATION, 1, NOW);
        Instant due = NOW.plus(INTERVAL);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            remind(CONVERSATION, due);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertLastNotifiedAt(NOW);
        assertThat(notifications.count()).isEqualTo(RECIPIENTS.size());
        assertThat(remind(CONVERSATION, due)).hasSize(RECIPIENTS.size());
    }
}
