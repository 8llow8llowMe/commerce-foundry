package com.commercefoundry.domainlayer.notification.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationBatchInsertPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OperatorNotificationRecipientQueryPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 수신자별 요약 알림 fan-out (#224 P1-2) — 수신자마다 고유 sourceId · 건수 · 한 번에 저장 · 입력 검증. */
class OperatorSummaryNotificationProcessorTest {
    private static final String TITLE = "출고 지연 주문 3건";
    private static final String LINK = "/orders?fulfillment=OVERDUE";
    private static final String SOURCE_TYPE = "ASSISTANT_FINDING";

    private final RecordingBatch batch = new RecordingBatch();
    private final OperatorSummaryNotificationProcessor processor = new OperatorSummaryNotificationProcessor(batch, new SnowflakeIdGenerator(2, 5));

    @Test
    void everyRecipientGetsItsOwnRowWhoseSourceIdIsItsOwnId() {
        var saved = processor.fanOut(List.of(31L, 7L, 19L), NotificationKind.ANOMALY, NotificationSeverity.WARNING, TITLE, LINK, SOURCE_TYPE);

        assertThat(batch.calls).hasSize(1);
        assertThat(saved).hasSize(3).extracting(Notification::recipientMemberId).containsExactly(31L, 7L, 19L);
        assertThat(saved).allSatisfy(notification -> {
            assertThat(notification.sourceId()).isEqualTo(notification.id());
            assertThat(notification.kind()).isEqualTo(NotificationKind.ANOMALY);
            assertThat(notification.severity()).isEqualTo(NotificationSeverity.WARNING);
            assertThat(notification.title()).isEqualTo(TITLE);
            assertThat(notification.linkPath()).isEqualTo(LINK);
            assertThat(notification.sourceType()).isEqualTo(SOURCE_TYPE);
            assertThat(notification.readAt()).isNull();
        });
        assertThat(saved).extracting(Notification::sourceId).doesNotHaveDuplicates();
        assertThat(batch.calls.getFirst()).extracting(Notification::version).containsOnlyNulls();
    }

    @Test
    void theCapOfRecipientsIsStoredInOneBatchWithDistinctSources() {
        var recipients = LongStream.rangeClosed(1, OperatorNotificationRecipientQueryPort.MAX_RECIPIENTS).boxed().toList();

        var saved = processor.fanOut(recipients, NotificationKind.ANOMALY, NotificationSeverity.CRITICAL, TITLE, null, SOURCE_TYPE);

        assertThat(batch.calls).hasSize(1);
        assertThat(saved).hasSize(OperatorNotificationRecipientQueryPort.MAX_RECIPIENTS);
        assertThat(saved).extracting(Notification::sourceId).doesNotHaveDuplicates();
        assertThat(saved).extracting(Notification::linkPath).containsOnlyNulls();
    }

    @Test
    void invalidRecipientListsAreRejectedBeforeAnyInsert() {
        var tooMany = LongStream.rangeClosed(1, OperatorNotificationRecipientQueryPort.MAX_RECIPIENTS + 1).boxed().toList();
        for (List<Long> recipients : Arrays.asList(null, List.<Long>of(), tooMany, List.of(0L), List.of(-1L), List.of(5L, 5L),
            Arrays.asList(5L, null))) {
            assertThatThrownBy(() -> processor.fanOut(recipients, NotificationKind.ANOMALY, NotificationSeverity.WARNING, TITLE, LINK, SOURCE_TYPE))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(batch.calls).isEmpty();
    }

    @Test
    void invalidContentIsRejectedBeforeAnyInsert() {
        assertThatThrownBy(() -> processor.fanOut(List.of(7L), NotificationKind.ANOMALY, NotificationSeverity.WARNING, " ", LINK, SOURCE_TYPE))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.fanOut(List.of(7L), NotificationKind.ANOMALY, NotificationSeverity.WARNING, TITLE, "orders", SOURCE_TYPE))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.fanOut(List.of(7L, 8L), NotificationKind.ANOMALY, NotificationSeverity.WARNING, TITLE, LINK, "finding"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.fanOut(List.of(7L), null, NotificationSeverity.WARNING, TITLE, LINK, SOURCE_TYPE))
            .isInstanceOf(NullPointerException.class);
        assertThat(batch.calls).isEmpty();
    }

    @Test
    void joinsTheCallersTransactionOnly() throws NoSuchMethodException {
        var method = OperatorSummaryNotificationProcessor.class.getMethod("fanOut", List.class, NotificationKind.class, NotificationSeverity.class,
            String.class, String.class, String.class);

        assertThat(method.getAnnotation(Transactional.class).propagation()).isEqualTo(Propagation.MANDATORY);
    }

    @Test
    void recipientLookupRunsOutsideAnyTransaction() throws NoSuchMethodException {
        var method = OperatorNotificationRecipientProcessor.class.getMethod("findRecipients", AdminPermission.class);

        assertThat(method.getAnnotation(Transactional.class).propagation()).isEqualTo(Propagation.NEVER);
    }

    /** 저장 포트 대역 — 받은 묶음을 기록하고 저장된 것처럼 생성 시각 · 버전을 채워 돌려준다. */
    private static final class RecordingBatch implements NotificationBatchInsertPort {
        final List<List<Notification>> calls = new ArrayList<>();

        @Override
        public List<Notification> insertAll(List<Notification> notifications) {
            calls.add(List.copyOf(notifications));
            var now = Instant.parse("2026-12-17T03:00:00Z");
            return notifications.stream().map(notification -> new Notification(notification.id(), notification.recipientMemberId(),
                notification.kind(), notification.severity(), notification.title(), notification.linkPath(), notification.sourceType(),
                notification.sourceId(), null, now, 0L)).toList();
        }
    }
}
