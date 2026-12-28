package com.commercefoundry.domainlayer.notification.application.service;

import com.commercefoundry.domainlayer.notification.application.command.DltAlertCommand;
import com.commercefoundry.domainlayer.notification.application.port.in.DltAlertEventUseCase;
import com.commercefoundry.domainlayer.notification.application.service.processor.DltAlertProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.messaging.event.TopicNames;
import java.util.List;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DltAlertEventFacade implements DltAlertEventUseCase {
    public static final List<String> TOPICS = List.of("operations.job-run.dlt", "order.order-expired.dlt", "order.order-canceled.dlt",
        "payment.payment-approved.dlt", "order.order-paid.dlt", "order.order-payment-rejected.dlt", "support.conversation-handoff-requested.dlt");
    /** 따로 켠 환경만 구독한다 (#1931). {@link #TOPICS} 에 넣으면 토픽이나 읽기 권한이 아직 없는 환경의 기존 알림까지 멈춘다. */
    public static final String MEMBER_WITHDRAWN_TOPIC = "auth.member-withdrawn.dlt";
    private final DltAlertProcessor processor;
    private final TopicNames topicNames;

    @Override
    public void receive(DltAlertCommand command) {
        if (Stream.concat(TOPICS.stream(), Stream.of(MEMBER_WITHDRAWN_TOPIC)).map(topicNames::qualified).noneMatch(command.topic()::equals)) {
            throw new IllegalArgumentException("Unsupported DLT topic");
        }
        // DLT alert metadata only; see anomaly-notifications.md.
        var recipientIds = processor.recipients();
        var severity = (command.topic().equals(topicNames.qualified("payment.payment-approved.dlt"))
            || command.topic().equals(topicNames.qualified("order.order-paid.dlt"))
            || command.topic().equals(topicNames.qualified("order.order-payment-rejected.dlt")))
            ? NotificationSeverity.CRITICAL : NotificationSeverity.WARNING;
        processor.record(command, recipientIds, severity);
    }
}
