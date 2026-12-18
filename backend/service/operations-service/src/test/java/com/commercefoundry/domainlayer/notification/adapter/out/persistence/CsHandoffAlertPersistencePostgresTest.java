package com.commercefoundry.domainlayer.notification.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.CsHandoffAlertEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.CsHandoffAlertRepository;
import com.commercefoundry.domainlayer.notification.application.command.ConversationHandoffAlertCommand;
import com.commercefoundry.domainlayer.notification.application.service.processor.ConversationHandoffAlertProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.CsHandoffReminderProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@EntityScan(basePackageClasses = CsHandoffAlertEntity.class)
@EnableJpaRepositories(basePackageClasses = CsHandoffAlertRepository.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"})
@Import({OperationsServiceFeaturesConfig.class, CsHandoffAlertAdapter.class, NotificationBatchInsertAdapter.class, ConversationHandoffAlertProcessor.class,
    CsHandoffReminderProcessor.class, CsHandoffAlertPersistenceContract.Config.class})
class CsHandoffAlertPersistencePostgresTest extends CsHandoffAlertPersistenceContract {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    /** 이미 알린 대화에 창이 지난 뒤 이관 두 건이 동시에 오면 — 조건부 UPDATE 가 줄을 세워 한 건만 알린다(예외 없이). */
    @RepeatedTest(3)
    void concurrentReHandoffsOfOneConversationNotifyOnce() throws Exception {
        record(CONVERSATION, 1, NOW);
        Instant later = NOW.plus(WINDOW);
        var results = race(() -> record(CONVERSATION, 2, later), () -> record(CONVERSATION, 3, later));
        assertThat(results).filteredOn(saved -> !saved.isEmpty()).singleElement().satisfies(saved -> assertThat(saved).hasSize(RECIPIENTS.size()));
        assertThat(notifications.count()).isEqualTo(2L * RECIPIENTS.size());
        assertThat(alerts.findAll()).hasSize(3).filteredOn(CsHandoffAlertEntity::isNotified).hasSize(2);
    }

    @RepeatedTest(3)
    void onlyFreshHandoffNotifiesWhenRacingWithSuppressedReplayAfterExpiry() throws Exception {
        Instant insideWindow = NOW.plus(WINDOW).minusSeconds(1);
        Instant afterExpiry = NOW.plus(WINDOW).plusSeconds(1);
        var first = new ConversationHandoffAlertCommand(CONVERSATION, 1, NOW.minusSeconds(1));
        var suppressed = new ConversationHandoffAlertCommand(CONVERSATION, 2, insideWindow.minusSeconds(1));
        var fresh = new ConversationHandoffAlertCommand(CONVERSATION, 3, afterExpiry.minusSeconds(1));

        var firstPublished = record(first, NOW);
        assertThat(firstPublished).extracting(Notification::recipientMemberId).containsExactlyInAnyOrderElementsOf(RECIPIENTS);
        assertThat(record(suppressed, insideWindow)).isEmpty();

        var results = race(() -> record(suppressed, afterExpiry), () -> record(fresh, afterExpiry));
        assertThat(results.getFirst()).isEmpty();
        var freshPublished = results.getLast();
        assertThat(freshPublished).extracting(Notification::recipientMemberId).containsExactlyInAnyOrderElementsOf(RECIPIENTS);
        assertStoredHandoffs(handoffDecision(first, true), handoffDecision(suppressed, false), handoffDecision(fresh, true));
        assertStoredNotifications(Stream.concat(firstPublished.stream(), freshPublished.stream()).toList());
        assertLastNotifiedAt(afterExpiry);
    }

    /**
     * 처음 보는 대화의 이관 두 건이 동시에 오면 — 억제 행 INSERT 가 기본키에서 부딪혀 한쪽이 실패하고, 컨슈머 재시도 한 번이면 억제로 끝난다. 알림은 한 번이다.
     */
    @RepeatedTest(3)
    void concurrentFirstHandoffsOfOneConversationNotifyOnceAfterRetry() throws Exception {
        long conversation = CONVERSATION + 50;
        var results = race(() -> recordWithOneRetry(conversation, 11), () -> recordWithOneRetry(conversation, 12));
        assertThat(results).filteredOn(saved -> !saved.isEmpty()).singleElement().satisfies(saved -> assertThat(saved).hasSize(RECIPIENTS.size()));
        assertThat(notifications.count()).isEqualTo(RECIPIENTS.size());
        assertThat(alerts.findAll()).hasSize(2).filteredOn(CsHandoffAlertEntity::isNotified).hasSize(1);
    }

    /** 같은 이벤트가 동시에 두 번 오면(재발행 겹침) 알림은 한 번이다. */
    @RepeatedTest(3)
    void concurrentDuplicateDeliveryNotifiesOnce() throws Exception {
        long conversation = CONVERSATION + 90;
        var results = race(() -> recordWithOneRetry(conversation, 21), () -> recordWithOneRetry(conversation, 21));
        assertThat(results).filteredOn(saved -> !saved.isEmpty()).hasSize(1);
        assertThat(notifications.count()).isEqualTo(RECIPIENTS.size());
        assertThat(alerts.count()).isEqualTo(1);
    }

    /** 두 인스턴스의 재알림 주기가 겹쳐(lease 만료) 같은 대화를 동시에 판정해도 — 조건부 UPDATE 가 줄을 세워 한쪽만 알린다. */
    @RepeatedTest(3)
    void concurrentRemindersOfOneConversationNotifyOnce() throws Exception {
        record(CONVERSATION, 1, NOW);
        Instant due = NOW.plus(INTERVAL);
        var results = race(() -> remind(CONVERSATION, due), () -> remind(CONVERSATION, due));
        assertThat(results).filteredOn(saved -> !saved.isEmpty()).singleElement().satisfies(saved -> assertThat(saved).hasSize(RECIPIENTS.size()));
        assertThat(notifications.count()).isEqualTo(2L * RECIPIENTS.size());
        assertLastNotifiedAt(due);
        // 다음 주기는 간격 안이라 알림이 없다
        assertThat(remind(CONVERSATION, due.plus(Duration.ofMinutes(5)))).isEmpty();
    }

    /** 재알림과 억제 창이 지난 새 이관이 동시에 오면 둘 중 하나만 알린다 — 같은 억제 행을 다툰다. */
    @RepeatedTest(3)
    void reminderRacingANewHandoffNotifiesOnce() throws Exception {
        record(CONVERSATION, 1, NOW);
        Instant due = NOW.plus(INTERVAL);
        var results = race(() -> remind(CONVERSATION, due), () -> record(CONVERSATION, 2, due));
        assertThat(results).filteredOn(saved -> !saved.isEmpty()).singleElement().satisfies(saved -> assertThat(saved).hasSize(RECIPIENTS.size()));
        assertThat(notifications.count()).isEqualTo(2L * RECIPIENTS.size());
    }

    /** 처음 보는 대화를 동시에 재알림하면 억제 행 INSERT 가 기본키에서 부딪혀 한쪽이 실패한다(Facade 는 그 대화만 건너뛴다). 알림은 한 번이다. */
    @RepeatedTest(3)
    void concurrentRemindersOfAnUnseenConversationNotifyOnce() throws Exception {
        long conversation = CONVERSATION + 70;
        var results = race(() -> remindOrEmpty(conversation, NOW), () -> remindOrEmpty(conversation, NOW));
        assertThat(results).filteredOn(saved -> !saved.isEmpty()).singleElement().satisfies(saved -> assertThat(saved).hasSize(RECIPIENTS.size()));
        assertThat(notifications.count()).isEqualTo(RECIPIENTS.size());
        assertThat(remind(conversation, NOW.plus(Duration.ofMinutes(5)))).isEmpty();
    }

    private List<Notification> remindOrEmpty(long conversationId, Instant now) {
        try {
            return remind(conversationId, now);
        } catch (DataIntegrityViolationException conflict) {
            return List.of();
        }
    }

    private List<Notification> recordWithOneRetry(long conversationId, long handoffId) {
        try {
            return record(conversationId, handoffId, NOW);
        } catch (DataIntegrityViolationException conflict) {
            // 컨슈머 재시도를 흉내 낸다 — 앞선 트랜잭션은 커밋됐다
            return record(conversationId, handoffId, NOW);
        }
    }

    private static List<List<Notification>> race(Callable<List<Notification>> first, Callable<List<Notification>> second) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<List<Notification>>> futures = new ArrayList<>();
            for (Callable<List<Notification>> task : List.of(first, second)) {
                futures.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return task.call();
                }));
            }
            List<List<Notification>> results = new ArrayList<>();
            for (Future<List<Notification>> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }
}
