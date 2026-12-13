package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.MessageEntity;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.domainlayer.guestsession.application.exception.GuestSessionException;
import com.commercefoundry.domainlayer.guestsession.application.exception.GuestSessionErrorCode;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(SupportMessageTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.datasource.type=com.zaxxer.hikari.HikariDataSource",
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
class MessagePostgresPersistenceTest extends MessagePersistenceContract {
    @Override
    Class<? extends RuntimeException> sequenceConflictType() {
        return com.commercefoundry.domainlayer.conversation.application.exception.ConversationException.class;
    }

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = SupportMessageTestPostgres.instance();

    @BeforeAll
    static void verifySharedDatabaseIsEmpty(@Autowired JdbcTemplate jdbc) {
        SupportMessageTestPostgres.assertEmpty(jdbc);
    }

    @AfterAll
    static void clearCommittedRows(@Autowired JdbcTemplate jdbc, @Autowired PlatformTransactionManager transactionManager) {
        SupportMessageTestPostgres.clearCommittedRows(jdbc, transactionManager);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void messageCheckViolationLogsConstraintWithoutContentOrClientKey(CapturedOutput output) {
        var parent = conversations.createForMember(11, ConversationLocale.KO);
        String contentMarker = "DbBodyProbe";
        String clientKey = "726090d5-f138-406f-a3a0-a81373c803e0";
        // 잘못된 순번으로 CHECK를 위반하면 PostgreSQL DETAIL에 메시지 행 전체가 들어갈 수 있다.
        var invalidMessage = MessageEntity.builder()
            .id(9001L).conversationId(parent.id()).seq(0).authorType(MessageAuthorType.CUSTOMER)
            .authorMemberId(11L).status(MessageStatus.COMPLETED).clientMessageId(clientKey).content(contentMarker + " synthetic support message")
            .build();

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> messageRepository.saveAndFlush(invalidMessage)))
            .rootCause().message()
            .contains("ck_support_message_state")
            .doesNotContain("Failing row contains", contentMarker, clientKey);
        assertThat(output.getAll())
            .contains("23514", "ck_support_message_state")
            .doesNotContain("Failing row contains", contentMarker, clientKey);
        assertThat(messageRepository.findById(9001L)).isEmpty();
    }

    @Test
    void sameParentNowaitAndRetryProducesOneReplayOrNextSequenceWhileOtherParentsProceed() throws Exception {
        var parent = conversations.createForMember(11, ConversationLocale.KO);
        var other = conversations.createForMember(12, ConversationLocale.KO); // 회원당 열린 대화 1개(#470 B2b-2)
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var holder = executor.submit(() -> tx.execute(status -> {
                var first = messages.appendForMember(parent.id(), 11, KEY, "hello");
                locked.countDown();
                await(release);
                return first;
            }));
            try {
                ready(locked, holder);
                var contender = executor.submit(() -> {
                    failure(() -> messages.appendForMember(parent.id(), 11, KEY, "hello"), ConversationErrorCode.LOCK_UNAVAILABLE);
                    failure(() -> messages.appendForMember(parent.id(), 11, NEXT_KEY, "next"), ConversationErrorCode.LOCK_UNAVAILABLE);
                    assertThat(messages.appendForMember(other.id(), 12, KEY, "independent").seq()).isEqualTo(1);
                });
                contender.get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            var first = holder.get(10, TimeUnit.SECONDS);
            assertThat(messages.appendForMember(parent.id(), 11, KEY, "hello")).isEqualTo(first);
            assertThat(messageRepository.findAll().stream().filter(row -> row.getConversationId() == parent.id()).count()).isEqualTo(1);
            assertThat(messages.appendForMember(parent.id(), 11, NEXT_KEY, "next").seq()).isEqualTo(2);
        }
    }

    @Test
    void aiAppendAndAgentAcceptanceSerializeThroughTheConversationRow() throws Exception {
        var parent = conversations.createForMember(11, ConversationLocale.KO);
        var firstSource = messages.appendForMember(parent.id(), 11, KEY, "first question");
        var nextSource = messages.appendForMember(parent.id(), 11, NEXT_KEY, "next question");
        var aiLocked = new CountDownLatch(1);
        var releaseAi = new CountDownLatch(1);
        var agentLocked = new CountDownLatch(1);
        var releaseAgent = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var aiHolder = executor.submit(() -> tx.execute(status -> {
                var stored = aiMessages.appendAiForMember(parent.id(), 11, firstSource.id(), "first reply");
                aiLocked.countDown();
                await(releaseAi);
                return stored;
            }));
            try {
                ready(aiLocked, aiHolder);
                failure(() -> requestHandoff(parent.id(), 11), ConversationErrorCode.LOCK_UNAVAILABLE);
                failure(() -> aiMessages.appendAiForMember(parent.id(), 11, firstSource.id(), "first reply"), ConversationErrorCode.LOCK_UNAVAILABLE);
            } finally {
                releaseAi.countDown();
            }
            var firstAi = aiHolder.get(10, TimeUnit.SECONDS);
            assertThat(aiMessages.appendAiForMember(parent.id(), 11, firstSource.id(), "first reply")).isEqualTo(firstAi);

            requestHandoff(parent.id(), 11);
            var acceptance = executor.submit(() -> tx.executeWithoutResult(status -> {
                accept(parent.id());
                agentLocked.countDown();
                await(releaseAgent);
            }));
            try {
                ready(agentLocked, acceptance);
                failure(() -> aiMessages.appendAiForMember(parent.id(), 11, nextSource.id(), "late reply"), ConversationErrorCode.LOCK_UNAVAILABLE);
            } finally {
                releaseAgent.countDown();
            }
            acceptance.get(10, TimeUnit.SECONDS);
            failure(() -> aiMessages.appendAiForMember(parent.id(), 11, nextSource.id(), "late reply"), ConversationErrorCode.MESSAGE_STATE_UNAVAILABLE);
            failure(() -> aiMessages.appendAiForMember(parent.id(), 11, firstSource.id(), "first reply"), ConversationErrorCode.MESSAGE_STATE_UNAVAILABLE);
            assertThat(messageRepository.count()).isEqualTo(3);
            assertThat(repository.findById(parent.id()).orElseThrow().getLastSeq()).isEqualTo(3);
            assertThat(aiMessages.isAiMessageInConversation(parent.id(), firstAi.id())).isTrue();
        }
    }

    @Test
    void revokeHoldingGuestRowRejectsMessageThenCommittedRevokeRejectsReplay() throws Exception {
        var guest = guests.issue();
        var parent = conversations.createForGuest(guest.token(), ConversationLocale.KO);
        messages.appendForGuest(parent.id(), guest.token(), KEY, "hello");
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var holder = executor.submit(() -> tx.executeWithoutResult(status -> {
                guests.revoke(guest.id());
                locked.countDown();
                await(release);
            }));
            try {
                ready(locked, holder);
                executor.submit(() -> assertThatThrownBy(() -> messages.appendForGuest(parent.id(), guest.token(), KEY, "hello"))
                    .isInstanceOfSatisfying(GuestSessionException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(GuestSessionErrorCode.LOCK_UNAVAILABLE))).get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            holder.get(10, TimeUnit.SECONDS);
        }
        assertThatThrownBy(() -> messages.appendForGuest(parent.id(), guest.token(), KEY, "hello"))
            .isInstanceOfSatisfying(GuestSessionException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(GuestSessionErrorCode.UNAVAILABLE));
        assertThat(messageRepository.count()).isEqualTo(1);
    }

    @Test
    void guestMessageAuthorizationHoldsRevokeUntilAppendCommits() throws Exception {
        var guest = guests.issue();
        var parent = conversations.createForGuest(guest.token(), ConversationLocale.KO);
        var appended = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attempting = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var holder = executor.submit(() -> tx.executeWithoutResult(status -> {
                messages.appendForGuest(parent.id(), guest.token(), KEY, "hello");
                appended.countDown();
                await(release);
            }));
            Future<?> revoke;
            try {
                ready(appended, holder);
                revoke = executor.submit(() -> {
                    attempting.countDown();
                    guests.revoke(guest.id());
                });
                ready(attempting, revoke);
                assertThatThrownBy(() -> revoke.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);
            } finally {
                release.countDown();
            }
            holder.get(10, TimeUnit.SECONDS);
            revoke.get(10, TimeUnit.SECONDS);
        }
        assertThat(messageRepository.count()).isEqualTo(1);
        assertThat(repository.findById(parent.id()).orElseThrow().getLastSeq()).isEqualTo(1);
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
