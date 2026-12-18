package com.commercefoundry.domainlayer.notification.adapter.out.stream;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.LowStockAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationPushProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentAnomalyAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * 업무별 전달기(1스레드 · 16배치)끼리 대기열을 나눈다 — 한 전달기가 꽉 차도 다른 전달기는 거절 · 지연 없이 제 스레드에서 보낸다.
 * 수신자별 요약 알림(#224 P1-3, 운영 비서 미출고)도 같은 격리 대상이다.
 */
class AlertPushIsolationTest {

    /** 격리를 확인하는 전달기 하나. 대기열을 채울 때는 수신자 1(막힘)을, 다른 전달기는 제 수신자를 쓴다. */
    enum Lane {
        PAYMENT_ANOMALY(PaymentAnomalyAlertPushAdapter.class, "payment_anomaly_push_rejected", "payment-anomaly-push", NotificationKind.ANOMALY, 2),
        LOW_STOCK(LowStockAlertPushAdapter.class, "low_stock_push_rejected", "low-stock-push", NotificationKind.LOW_STOCK, 3),
        OPERATOR_SUMMARY(OperatorSummaryNotificationPushAdapter.class, "operator_summary_push_rejected", "operator-summary-push", NotificationKind.ANOMALY, 4);

        private final Class<?> adapter;
        private final String rejection;
        private final String thread;
        private final NotificationKind kind;
        private final long recipient;

        Lane(Class<?> adapter, String rejection, String thread, NotificationKind kind, long recipient) {
            this.adapter = adapter;
            this.rejection = rejection;
            this.thread = thread;
            this.kind = kind;
            this.recipient = recipient;
        }

        Consumer<List<Notification>> sender(AnnotationConfigApplicationContext context) {
            return switch (this) {
                case PAYMENT_ANOMALY -> context.getBean(PaymentAnomalyAlertPushProcessor.class)::enqueue;
                case LOW_STOCK -> context.getBean(LowStockAlertPushProcessor.class)::enqueue;
                case OPERATOR_SUMMARY -> context.getBean(OperatorSummaryNotificationPushProcessor.class)::push;
            };
        }
    }

    @ParameterizedTest
    @EnumSource(Lane.class)
    void aFullQueueDoesNotRejectOrDelayTheOtherAlerts(Lane saturatedLane) throws InterruptedException {
        var push = new NotificationPushAdapter();
        var blocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var drained = new CountDownLatch(17);
        var deliveredIds = new ConcurrentLinkedQueue<String>();
        var others = Arrays.stream(Lane.values()).filter(lane -> lane != saturatedLane).toList();
        var otherDelivered = new CountDownLatch(others.size());
        var otherThreads = new ConcurrentHashMap<Long, String>();
        push.register(1, message -> {
            if (message.notificationId().equals("1")) {
                blocked.countDown();
                awaitRelease(release);
            }
            deliveredIds.add(message.notificationId());
            drained.countDown();
        });
        for (var other : others) {
            push.register(other.recipient, message -> {
                otherThreads.put(other.recipient, Thread.currentThread().getName());
                otherDelivered.countDown();
            });
        }

        var logger = (Logger) LoggerFactory.getLogger(saturatedLane.adapter);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        try (var context = context(push)) {
            try {
                var saturated = saturatedLane.sender(context);
                saturated.accept(batch(1, 1, saturatedLane.kind));
                assertThat(blocked.await(5, TimeUnit.SECONDS)).isTrue();

                for (int id = 2; id <= 18; id++) {
                    saturated.accept(batch(id, 1, saturatedLane.kind));
                }
                assertThat(logs.list).singleElement()
                    .satisfies(event -> assertThat(event.getFormattedMessage()).isEqualTo(saturatedLane.rejection + " reason=capacity"));

                long id = 19;
                for (var other : others) {
                    other.sender(context).accept(batch(id++, other.recipient, other.kind));
                }
                assertThat(otherDelivered.await(5, TimeUnit.SECONDS)).isTrue();
                for (var other : others) {
                    assertThat(otherThreads).containsEntry(other.recipient, other.thread);
                }
                assertThat(deliveredIds).isEmpty();

                release.countDown();
                assertThat(drained.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(deliveredIds).containsExactlyElementsOf(IntStream.rangeClosed(1, 17).mapToObj(Integer::toString).toList());
            } finally {
                release.countDown();
            }
        } finally {
            logger.detachAppender(logs);
            logs.stop();
        }
    }

    private static AnnotationConfigApplicationContext context(NotificationPushAdapter push) {
        var context = new AnnotationConfigApplicationContext();
        context.registerBean(NotificationPushPort.class, () -> push);
        context.register(PaymentAnomalyAlertPushAdapter.class, PaymentAnomalyAlertPushProcessor.class,
            LowStockAlertPushAdapter.class, LowStockAlertPushProcessor.class,
            OperatorSummaryNotificationPushAdapter.class, OperatorSummaryNotificationPushProcessor.class);
        context.refresh();
        return context;
    }

    private static List<Notification> batch(long id, long recipient, NotificationKind kind) {
        return List.of(new Notification(id, recipient, kind, NotificationSeverity.WARNING, "테스트 알림", "/admin/notifications",
            "TEST_ALERT", id, null, null, null));
    }

    private static void awaitRelease(CountDownLatch release) {
        try {
            assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
