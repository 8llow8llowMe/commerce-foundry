package com.commercefoundry.domainlayer.notification.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.application.command.DltAlertCommand;
import com.commercefoundry.domainlayer.notification.application.port.out.DltAlertStatePort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRepositoryPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.DltAlertProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.DltAlertState;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.global.properties.DltAlertProperties;
import com.commercefoundry.messaging.event.TopicNames;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 토픽별 알림 문구 · 심각도 · 이동 화면. */
class DltAlertEventFacadeTest {

    private static final String AUTOMATION = "자동 처리에 확인이 필요합니다. 담당자는 점검해 주세요.";
    private static final String PAYMENT = "결제 처리에 확인이 필요합니다. 담당자는 즉시 점검해 주세요.";
    private static final String WITHDRAWAL = "탈퇴한 회원의 남은 정보를 지우는 작업이 실패했습니다. 개발 담당자에게 확인을 요청해 주세요.";

    private final NotificationRecipientPort recipients = mock(NotificationRecipientPort.class);
    private final DltAlertStatePort states = mock(DltAlertStatePort.class);
    private final NotificationRepositoryPort notifications = mock(NotificationRepositoryPort.class);
    private final SnowflakeIdGenerator ids = mock(SnowflakeIdGenerator.class);
    private final DltAlertEventFacade facade = new DltAlertEventFacade(
        new DltAlertProcessor(recipients, states, notifications, mock(NotificationPushPort.class), ids, Clock.systemUTC(),
            new DltAlertProperties(true, Duration.ofHours(1), true)),
        new TopicNames("dlt.test", "operations"));

    @BeforeEach
    void openSynchronization() {
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void closeSynchronization() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
        "operations.job-run.dlt, WARNING, " + AUTOMATION + ", /admin/jobs",
        "order.order-expired.dlt, WARNING, " + AUTOMATION + ", -",
        "order.order-canceled.dlt, WARNING, " + AUTOMATION + ", -",
        "payment.payment-approved.dlt, CRITICAL, " + PAYMENT + ", /admin/payments",
        "order.order-paid.dlt, CRITICAL, " + PAYMENT + ", /admin/payments",
        "order.order-payment-rejected.dlt, CRITICAL, " + PAYMENT + ", /admin/payments",
        "support.conversation-handoff-requested.dlt, WARNING, " + AUTOMATION + ", /admin/support/conversations",
        "auth.member-withdrawn.dlt, WARNING, " + WITHDRAWAL + ", -"
    })
    void eachTopicKeepsItsWordingSeverityAndLink(String topic, NotificationSeverity severity, String title, String link) {
        String qualified = "dlt.test." + topic;
        when(recipients.findAllActiveAdminIds()).thenReturn(List.of(7L));
        when(ids.generateId()).thenReturn(1L);
        when(states.lockTopic(qualified)).thenReturn(new DltAlertState(qualified, null));
        when(states.checkpoint(qualified, 0)).thenReturn(-1L);

        facade.receive(new DltAlertCommand(qualified, 0, 3));

        var saved = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).insert(saved.capture());
        assertThat(saved.getValue().severity()).isEqualTo(severity);
        assertThat(saved.getValue().title()).isEqualTo(title);
        assertThat(saved.getValue().linkPath()).isEqualTo(link);
    }

    @Test
    void unlistedTopicIsRejected() {
        assertThatThrownBy(() -> facade.receive(new DltAlertCommand("dlt.test.auth.marketing-consent-changed.dlt", 0, 3)))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(recipients, states, notifications);
    }
}
