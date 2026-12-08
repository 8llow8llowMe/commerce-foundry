package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationAdminResponses;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.model.ConversationAdminQuery;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.RepeatedTest;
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
    "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "com.commercefoundry.domainlayer.conversation.adapter.out.persistence.ConversationAdminPostgresPersistenceTest$SqlProbe",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
class ConversationAdminPostgresPersistenceTest extends ConversationAdminPersistenceContract {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Test
    void waitWindowPageAndCountUseTheSameSnapshotAcrossAnAssignment() {
        long oldest = waiting(11, NOW.minusSeconds(120));
        long next = waiting(12, NOW.minusSeconds(60));
        var query = new ConversationAdminQuery(ConversationStatus.WAITING_AGENT, false, 0, 1, new HandoffRequestedWindow(null, NOW));

        var page = readDuringAssignment(sql -> sql.startsWith("select count(") && sql.contains(" from support.support_conversation "),
            oldest, () -> admin.list(query, ADMIN));

        assertThat(page.contents()).extracting(ConversationAdminResponses.Summary::id).containsExactly(Long.toString(oldest));
        assertThat(page.totalElements()).isEqualTo(2);
        assertThat(page.totalPages()).isEqualTo(2);

        var refreshed = admin.list(query, ADMIN);
        assertThat(refreshed.contents()).extracting(ConversationAdminResponses.Summary::id).containsExactly(Long.toString(next));
        assertThat(refreshed.totalElements()).isEqualTo(1);
        assertThat(refreshed.totalPages()).isEqualTo(1);
    }

    @Test
    void detailSummaryAndEventsUseTheSameSnapshotAcrossAnAssignment() {
        long id = waiting(11, NOW.minusSeconds(60));

        var detail = readDuringAssignment(sql -> sql.startsWith("select ") && sql.contains(" from support.support_conversation_event "),
            id, () -> admin.get(id));

        assertThat(detail.conversation().status().code()).isEqualTo("WAITING_AGENT");
        assertThat(detail.conversation().assigneeMemberId()).isNull();
        assertThat(detail.events()).isEmpty();

        var refreshed = admin.get(id);
        assertThat(refreshed.conversation().status().code()).isEqualTo("HUMAN_ACTIVE");
        assertThat(refreshed.conversation().assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        assertThat(refreshed.events()).singleElement().satisfies(event -> {
            assertThat(event.kind().code()).isEqualTo("ASSIGNED");
            assertThat(event.assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        });
    }

    @RepeatedTest(3)
    void concurrentAcceptsHaveExactlyOneWinnerAndTheLoserGets021() throws Exception {
        long id = waiting(11, NOW.minusSeconds(60));
        var start = new CountDownLatch(1);
        List<Future<String>> attempts = new ArrayList<>();
        try (var executor = Executors.newFixedThreadPool(2)) {
            for (long actor : new long[] {ADMIN, OTHER_ADMIN}) {
                attempts.add(executor.submit(() -> {
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("start signal timed out");
                    }
                    try {
                        return admin.assign(id, actor).conversation().assigneeMemberId();
                    } catch (ConversationException exception) {
                        return exception.getErrorCode().getCode();
                    }
                }));
            }
            start.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> attempt : attempts) {
                results.add(attempt.get(20, TimeUnit.SECONDS));
            }
            assertThat(results).containsOnlyOnce(ConversationErrorCode.ALREADY_TAKEN.getCode());
            var stored = repository.findById(id).orElseThrow();
            assertThat(stored.getStatus()).isEqualTo(ConversationStatus.HUMAN_ACTIVE);
            assertThat(results).contains(Long.toString(stored.getAssigneeMemberId()));
            assertThat(eventRepository.findByConversationIdOrderByIdAsc(id)).singleElement()
                .satisfies(event -> assertThat(event.getAssigneeMemberId()).isEqualTo(stored.getAssigneeMemberId()));
        }
    }

    private <T> T readDuringAssignment(Predicate<String> secondSelect, long conversationId, Supplier<T> read) {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            SqlProbe.BEFORE_STATEMENT.set(sql -> {
                if (secondSelect.test(sql)) {
                    SqlProbe.BEFORE_STATEMENT.remove();
                    // 첫 SELECT 이후 별도 스레드에서 실제 배정을 커밋하고 두 번째 SELECT를 실행한다.
                    assertThat(executor.submit(() -> admin.assign(conversationId, ADMIN))).succeedsWithin(10, TimeUnit.SECONDS);
                }
            });
            T result = read.get();
            assertThat(SqlProbe.BEFORE_STATEMENT.get()).as("second SELECT intercepted").isNull();
            return result;
        } finally {
            SqlProbe.BEFORE_STATEMENT.remove();
        }
    }

    public static class SqlProbe implements StatementInspector {
        private static final ThreadLocal<Consumer<String>> BEFORE_STATEMENT = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            var callback = BEFORE_STATEMENT.get();
            if (callback != null) {
                callback.accept(sql);
            }
            return sql;
        }
    }
}
