package com.commercefoundry.domainlayer.reorderexplanation.application.service;

import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.REORDER_EXPLANATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.adapter.out.event.JobDispatchEventAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.JobRepositoryAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.entity.JobEntity;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobRepository;
import com.commercefoundry.domainlayer.job.application.mapper.JobMapperImpl;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobFinishedEvent;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.support.JobFixtures;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationRegistrationResponse;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.presenter.ReorderExplanationInternalPresenter;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.ReorderExplanationInputRepositoryAdapter;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.ReorderExplanationRegistrationRepositoryAdapter;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationRegistrationEntity;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationRegistrationCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationErrorCode;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationException;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationRegistrationPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationRegistrationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationInputProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationRegistrationProcessor;
import com.commercefoundry.global.messaging.JpaOutboxStore;
import com.commercefoundry.global.messaging.OutboxEntity;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.publish.EventPublisher;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@DataJpaTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:reorder-registration;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.properties.hibernate.default_schema=operations"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = ReorderExplanationRegistrationH2Test.Config.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ReorderExplanationRegistrationH2Test {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long SKU = 9_007_199_254_740_993L;
    private static final long OWNER = 701;
    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00.123456Z");
    private static final Instant CALCULATED_AT = NOW.minusSeconds(60);
    private static final ReorderExplanationRegistrationCommand REQUEST = new ReorderExplanationRegistrationCommand(SKU, CALCULATED_AT, OWNER);
    private static final Facts CURRENT = new Facts("변경된 이름", 28, 20, 6, 3, 2, 9, 3, null, List.of());
    private static final String DEDUP = "reorder-explanation:" + SKU + ":" + CALCULATED_AT + ":v1";

    @Autowired private ReorderExplanationRegistrationFacade facade;
    @Autowired private ReorderExplanationRegistrationProcessor processor;
    @Autowired private ReorderExplanationInputPort inputPort;
    @Autowired private JobRegistrationProcessor jobRegistration;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private OutboxRepository outbox;
    @Autowired private DataSource dataSource;
    @Autowired private PlatformTransactionManager transactions;
    @MockitoBean private ReorderExplanationRegistrationSnapshotPort snapshots;
    @MockitoSpyBean private ReorderExplanationRegistrationPort receipts;
    @MockitoSpyBean private ReorderExplanationInputProcessor inputs;

    @BeforeEach
    void prepare() {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("delete from operations.reorder_explanation_registration");
        jdbc.update("delete from operations.reorder_explanation_input");
        jdbc.update("delete from operations.outbox");
        jdbc.update("delete from operations.job");
        when(snapshots.load(REQUEST.key())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return CURRENT;
        });
    }

    @Test
    void preservesPreparedInputAndReplaysTerminalReceiptWithHandlerOff() {
        var tx = new TransactionTemplate(transactions);
        var original = tx.execute(status -> {
            var facts = new Facts("최초 이름", 28, 20, 4, 2, 1, 7, null, null, List.of());
            var captured = inputs.capture(new PrepareReorderExplanationInputCommand(REQUEST.key(), OWNER, facts));
            inputs.insert(captured);
            return captured;
        });
        var response = tx.execute(status -> facade.register(REQUEST));
        long jobId = Long.parseLong(response.jobId());
        var job = jobs.findById(jobId).orElseThrow();
        assertThat(job.type()).isEqualTo(REORDER_EXPLANATION);
        assertThat(job.requestedByMemberId()).isEqualTo(OWNER);
        assertThat(job.dedupKey()).isEqualTo(DEDUP);
        var payload = JSON.readTree(job.payloadJson());
        assertThat(payload.size()).isEqualTo(4);
        assertThat(payload.path("skuId").longValue()).isEqualTo(SKU);
        assertThat(payload.path("calculatedAt").stringValue()).isEqualTo(CALCULATED_AT.toString());
        assertThat(payload.path("recipeVersion").stringValue()).isEqualTo("v1");
        assertThat(payload.path("inputHash").stringValue()).isEqualTo(original.inputHash());
        assertThat(inputPort.find(REQUEST.key())).contains(original);

        var event = tx.execute(status -> {
            var running = jobs.update(job.claim("worker", NOW, Duration.ofMinutes(5)));
            return JobFinishedEvent.of(jobs.update(running.succeed("{}", NOW.plusSeconds(1))));
        });
        assertThat(event.jobId()).isEqualTo(jobId);
        assertThat(event.type()).isEqualTo(REORDER_EXPLANATION);
        assertThat(event.requestedByMemberId()).isEqualTo(OWNER);
        assertThat(event.status()).isEqualTo(JobStatus.SUCCEEDED);

        var disabled = new ReorderExplanationRegistrationFacade(processor, jobRegistration,
            new JobHandlerProcessor(JobFixtures.handlers(), JobFixtures.properties()), new ReorderExplanationInternalPresenter(), transactions);
        assertThat(disabled.register(REQUEST)).isEqualTo(response);
        assertFailure(() -> disabled.register(new ReorderExplanationRegistrationCommand(SKU, CALCULATED_AT, OWNER + 1)),
            ReorderExplanationErrorCode.INPUT_CONFLICT);
        assertFailure(() -> disabled.register(new ReorderExplanationRegistrationCommand(SKU, CALCULATED_AT.plusSeconds(1), OWNER)),
            ReorderExplanationErrorCode.UNAVAILABLE);
        verify(snapshots).load(REQUEST.key());
        verifyNoMoreInteractions(snapshots);
        assertThat(count("reorder_explanation_registration")).isOne();
        assertThat(outbox.count()).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentRegistrationOnlyCommitsOneInputJobSignalAndReceipt(boolean differentOwners) throws Exception {
        var barrier = new CyclicBarrier(2);
        doAnswer(call -> {
            barrier.await(5, TimeUnit.SECONDS);
            return call.callRealMethod();
        }).when(inputs).insert(any());

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> attempt(REQUEST));
            var second = executor.submit(() -> attempt(new ReorderExplanationRegistrationCommand(SKU, CALCULATED_AT, differentOwners ? OWNER + 1 : OWNER)));
            var outcomes = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            if (differentOwners) {
                assertThat(outcomes).contains(ReorderExplanationErrorCode.INPUT_CONFLICT);
                assertThat(outcomes).filteredOn(ReorderExplanationRegistrationResponse.class::isInstance).hasSize(1);
            } else {
                assertThat(outcomes.get(0)).isInstanceOf(ReorderExplanationRegistrationResponse.class).isEqualTo(outcomes.get(1));
            }
        }
        assertThat(count("reorder_explanation_input")).isOne();
        assertThat(count("job")).isOne();
        assertThat(outbox.count()).isOne();
        assertThat(count("reorder_explanation_registration")).isOne();
    }

    @Test
    void failureAfterReceiptInsertRollsBackBeforeSameKeyCanRetry() {
        doAnswer(call -> {
            call.callRealMethod();
            throw new IllegalStateException("등록 저장 뒤 실패");
        }).doCallRealMethod().when(receipts).insert(any());

        assertFailure(() -> facade.register(REQUEST), ReorderExplanationErrorCode.UNAVAILABLE);
        assertThat(count("reorder_explanation_input")).isZero();
        assertThat(count("job")).isZero();
        assertThat(outbox.count()).isZero();
        assertThat(count("reorder_explanation_registration")).isZero();

        assertThat(facade.register(REQUEST).jobId()).isNotBlank();
        assertThat(count("reorder_explanation_registration")).isOne();
        assertThat(outbox.count()).isOne();
    }

    @Test
    void existingActiveJobWithoutReceiptCannotBeRetroactivelyBound() {
        jobRegistration.register(new JobRequest(REORDER_EXPLANATION, "{}", DEDUP, OWNER + 1, 0, null));

        assertFailure(() -> facade.register(REQUEST), ReorderExplanationErrorCode.UNAVAILABLE);
        assertThat(count("reorder_explanation_input")).isZero();
        assertThat(count("reorder_explanation_registration")).isZero();
        assertThat(count("job")).isOne();
        assertThat(outbox.count()).isOne();
    }

    @Test
    void snapshotFailureAfterAnotherRegistrationCommitsReplaysItsReceipt() {
        var firstLookup = new AtomicBoolean(true);
        var winner = new AtomicReference<ReorderExplanationRegistrationResponse>();
        when(snapshots.load(REQUEST.key())).thenAnswer(call -> {
            if (firstLookup.getAndSet(false)) {
                winner.set(facade.register(REQUEST));
                throw new ReorderExplanationException(ReorderExplanationErrorCode.SNAPSHOT_STALE);
            }
            return CURRENT;
        });

        assertThat(facade.register(REQUEST)).isEqualTo(winner.get());
        assertThat(count("reorder_explanation_registration")).isOne();
        assertThat(outbox.count()).isOne();
    }

    @Test
    void snapshotFailureWithoutAReceiptKeepsItsOriginalStatus() {
        when(snapshots.load(REQUEST.key())).thenThrow(new ReorderExplanationException(ReorderExplanationErrorCode.SNAPSHOT_NOT_FOUND));

        assertFailure(() -> facade.register(REQUEST), ReorderExplanationErrorCode.SNAPSHOT_NOT_FOUND);
        assertThat(count("reorder_explanation_registration")).isZero();
        assertThat(outbox.count()).isZero();
    }

    private Object attempt(ReorderExplanationRegistrationCommand command) {
        try {
            return facade.register(command);
        } catch (ReorderExplanationException rejected) {
            return rejected.getErrorCode();
        }
    }

    private static void assertFailure(Runnable operation, ReorderExplanationErrorCode code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ReorderExplanationException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo(code);
            assertThat(failure.getCause()).isNull();
        });
    }

    private int count(String table) {
        return new JdbcTemplate(dataSource).queryForObject("select count(*) from operations." + table, Integer.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableJpaAuditing
    @EntityScan(basePackageClasses = {JobEntity.class, OutboxEntity.class, ReorderExplanationRegistrationEntity.class})
    @EnableJpaRepositories(basePackageClasses = {JobRepository.class, OutboxRepository.class})
    @Import({JobRegistrationProcessor.class, JobRepositoryAdapter.class, JobMapperImpl.class, JobDispatchEventAdapter.class, JpaOutboxStore.class,
        ReorderExplanationRegistrationFacade.class, ReorderExplanationRegistrationProcessor.class, ReorderExplanationInputProcessor.class,
        ReorderExplanationInputRepositoryAdapter.class, ReorderExplanationRegistrationRepositoryAdapter.class, ReorderExplanationInternalPresenter.class})
    static class Config {

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        SnowflakeIdGenerator ids() {
            return new SnowflakeIdGenerator(1, 1);
        }

        @Bean
        JobHandlerProcessor handlers() {
            return new JobHandlerProcessor(JobFixtures.handlers(JobFixtures.handler(REORDER_EXPLANATION)), JobFixtures.properties());
        }

        @Bean
        EventPublisher events(JpaOutboxStore store, Clock clock) {
            return new EventPublisher(() -> store, new EventEnvelopeCodec(65_536), "operations-service", clock);
        }
    }
}
