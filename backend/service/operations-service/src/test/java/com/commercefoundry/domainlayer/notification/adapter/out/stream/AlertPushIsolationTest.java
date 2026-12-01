package com.commercefoundry.domainlayer.notification.adapter.out.stream;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.LowStockAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentAnomalyAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class AlertPushIsolationTest {

    @ParameterizedTest
    @EnumSource(value = NotificationKind.class, names = {"ANOMALY", "LOW_STOCK"})
    void aFullQueueDoesNotRejectOrDelayTheOtherAlert(NotificationKind saturatedKind) throws InterruptedException {
        boolean saturateAnomaly = saturatedKind == NotificationKind.ANOMALY;
        NotificationKind otherKind = saturateAnomaly ? NotificationKind.LOW_STOCK : NotificationKind.ANOMALY;
        var push = new NotificationPushAdapter();
        var blocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var drained = new CountDownLatch(17);
        var otherDelivered = new CountDownLatch(1);
        var deliveredIds = new ConcurrentLinkedQueue<String>();
        var otherThread = new AtomicReference<String>();
        push.register(1, message -> {
            if (message.notificationId().equals("1")) {
                blocked.countDown();
                awaitRelease(release);
            }
            deliveredIds.add(message.notificationId());
            drained.countDown();
        });
        push.register(2, message -> {
            otherThread.set(Thread.currentThread().getName());
            otherDelivered.countDown();
        });

        var logger = (Logger) LoggerFactory.getLogger(saturateAnomaly ? PaymentAnomalyAlertPushAdapter.class : LowStockAlertPushAdapter.class);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        try (var context = context(push)) {
            try {
                Consumer<List<Notification>> anomaly = context.getBean(PaymentAnomalyAlertPushProcessor.class)::enqueue;
                Consumer<List<Notification>> lowStock = context.getBean(LowStockAlertPushProcessor.class)::enqueue;
                var saturated = saturateAnomaly ? anomaly : lowStock;
                var other = saturateAnomaly ? lowStock : anomaly;
                saturated.accept(batch(1, 1, saturatedKind));
                assertThat(blocked.await(5, TimeUnit.SECONDS)).isTrue();

                for (int id = 2; id <= 18; id++) {
                    saturated.accept(batch(id, 1, saturatedKind));
                }
                String rejection = saturateAnomaly ? "payment_anomaly_push_rejected" : "low_stock_push_rejected";
                assertThat(logs.list).singleElement()
                    .satisfies(event -> assertThat(event.getFormattedMessage()).isEqualTo(rejection + " reason=capacity"));

                other.accept(batch(19, 2, otherKind));
                assertThat(otherDelivered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(otherThread.get()).isEqualTo(saturateAnomaly ? "low-stock-push" : "payment-anomaly-push");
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
            LowStockAlertPushAdapter.class, LowStockAlertPushProcessor.class);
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
