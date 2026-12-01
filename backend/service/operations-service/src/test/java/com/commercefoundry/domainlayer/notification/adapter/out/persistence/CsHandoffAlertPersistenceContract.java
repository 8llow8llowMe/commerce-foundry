package com.commercefoundry.domainlayer.notification.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.CsHandoffAlertRepository;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.CsHandoffAlertWindowRepository;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.NotificationRepository;
import com.commercefoundry.domainlayer.notification.application.command.ConversationHandoffAlertCommand;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.ConversationHandoffAlertProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 상담원 이관 알림(#471-B2)의 중복 방지 · 재이관 억제 · 원자성을 H2 · PostgreSQL 에서 같이 본다. 수신자 자격 조회는 포트 대역으로 검증한다.
 */
abstract class CsHandoffAlertPersistenceContract {
    static final Instant NOW = Instant.parse("2026-11-29T01:00:00Z");
    static final Duration WINDOW = Duration.ofMinutes(10);
    static final List<Long> RECIPIENTS = List.of(7L, 8L);
    static final long CONVERSATION = 1001L;

    @Autowired ConversationHandoffAlertProcessor processor;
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
        return processor.record(new ConversationHandoffAlertCommand(conversationId, handoffId, now.minusSeconds(1)), RECIPIENTS, now, WINDOW);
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
}
