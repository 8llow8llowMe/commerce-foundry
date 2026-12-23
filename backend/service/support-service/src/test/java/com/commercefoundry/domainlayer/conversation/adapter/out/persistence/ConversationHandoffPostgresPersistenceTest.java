package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.datasource.type=com.zaxxer.hikari.HikariDataSource",
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
class ConversationHandoffPostgresPersistenceTest extends ConversationHandoffPersistenceContract {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Test
    void handoffDuringInFlightMessageWriteFailsFastWithoutPartialRows() throws Exception {
        var conversation = conversations.createForMember(MEMBER, ConversationLocale.KO);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var holder = executor.submit(() -> tx.execute(status -> {
                var message = messages.appendForMember(conversation.id(), MEMBER, KEY, "hello");
                locked.countDown();
                await(release);
                return message;
            }));
            try {
                ready(locked, holder);
                executor.submit(() -> failure(() -> web.requestHandoff(conversation.id(), MEMBER, null), ConversationErrorCode.LOCK_UNAVAILABLE))
                    .get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            holder.get(10, TimeUnit.SECONDS);
        }
        assertThat(eventRepository.count()).isZero();
        assertThat(web.requestHandoff(conversation.id(), MEMBER, null).status()).isEqualTo("WAITING_AGENT");
        var stored = repository.findById(conversation.id()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(ConversationStatus.WAITING_AGENT);
        assertThat(stored.getLastSeq()).isEqualTo(1);
        assertThat(eventRepository.count()).isEqualTo(1);
    }

    @Test
    void resolutionDuringAnInFlightAnswerWriteFailsFastAndThenSeesTheNewAnswer() throws Exception {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        long question = messages.appendForMember(id, MEMBER, KEY, "hello").id();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        long answer;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var holder = executor.submit(() -> tx.execute(status -> {
                long stored = messageProcessor.storeGroundedAi(messageProcessor.lockForMember(id, MEMBER), question, "answer", 10, 1).id();
                locked.countDown();
                await(release);
                return stored;
            }));
            try {
                ready(locked, holder);
                executor.submit(() -> failure(() -> web.confirmResolved(id, MEMBER, null, question), ConversationErrorCode.LOCK_UNAVAILABLE))
                    .get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            answer = holder.get(10, TimeUnit.SECONDS);
        }
        assertThat(eventRepository.count()).isZero();
        assertThat(web.confirmResolved(id, MEMBER, null, answer).status()).isEqualTo("RESOLVED");
        assertThat(eventRepository.count()).isEqualTo(1);
    }

    @Test
    void racingAutomaticHandoffsLeaveOneTransitionAfterRetry() throws Exception {
        var conversation = conversations.createForMember(MEMBER, ConversationLocale.KO);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        String retryKey = "12345678-1234-1234-1234-123456789abd";
        try (var executor = Executors.newFixedThreadPool(2)) {
            var holder = executor.submit(() -> tx.execute(status -> {
                var message = web.append(conversation.id(), MEMBER, null, KEY, "상품이 파손됐어요");
                locked.countDown();
                await(release);
                return message;
            }));
            try {
                ready(locked, holder);
                executor.submit(() -> failure(() -> web.append(conversation.id(), MEMBER, null, retryKey, "환불 승인 요청"),
                    ConversationErrorCode.LOCK_UNAVAILABLE)).get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            holder.get(10, TimeUnit.SECONDS);
        }

        web.append(conversation.id(), MEMBER, null, retryKey, "환불 승인 요청");
        assertThat(repository.findById(conversation.id()).orElseThrow().getStatus()).isEqualTo(ConversationStatus.WAITING_AGENT);
        assertThat(messageRepository.count()).isEqualTo(2);
        assertThat(eventRepository.count()).isEqualTo(1);
        assertThat(outboxRepository.count()).isEqualTo(1);
    }

    private static void await(CountDownLatch signal) {
        try {
            if (!signal.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for transaction coordination");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted transaction coordination", failure);
        }
    }

    private static void ready(CountDownLatch signal, Future<?> worker) throws Exception {
        if (!signal.await(10, TimeUnit.SECONDS)) {
            worker.get(1, TimeUnit.SECONDS);
            throw new AssertionError("Worker completed without reaching coordination point");
        }
    }
}
