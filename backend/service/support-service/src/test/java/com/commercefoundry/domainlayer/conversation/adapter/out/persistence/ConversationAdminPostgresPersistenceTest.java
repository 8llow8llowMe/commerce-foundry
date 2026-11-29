package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.RepeatedTest;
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
class ConversationAdminPostgresPersistenceTest extends ConversationAdminPersistenceContract {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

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
}
