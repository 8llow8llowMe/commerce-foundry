package com.commercefoundry.domainlayer.sizechartgeneration.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.adapter.out.event.JobDispatchEventAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.JobRepositoryAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.entity.JobEntity;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobRepository;
import com.commercefoundry.domainlayer.job.application.info.JobDispatchResult;
import com.commercefoundry.domainlayer.job.application.mapper.JobMapper;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.JobWorkerFacade;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultUploadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.support.JobFixtures;
import com.commercefoundry.domainlayer.sizechartgeneration.adapter.in.internal.dto.response.SizeChartGenerationRegistrationResponse;
import com.commercefoundry.domainlayer.sizechartgeneration.adapter.in.internal.presenter.SizeChartGenerationInternalPresenter;
import com.commercefoundry.domainlayer.sizechartgeneration.adapter.out.persistence.SizeChartGenerationReceiptRepositoryAdapter;
import com.commercefoundry.domainlayer.sizechartgeneration.adapter.out.persistence.entity.SizeChartGenerationReceiptEntity;
import com.commercefoundry.domainlayer.sizechartgeneration.adapter.out.persistence.repository.SizeChartGenerationReceiptRepository;
import com.commercefoundry.domainlayer.sizechartgeneration.application.command.SizeChartGenerationRegisterCommand;
import com.commercefoundry.domainlayer.sizechartgeneration.application.exception.SizeChartGenerationErrorCode;
import com.commercefoundry.domainlayer.sizechartgeneration.application.exception.SizeChartGenerationException;
import com.commercefoundry.domainlayer.sizechartgeneration.application.model.SizeChartGenerationRemoteFailure;
import com.commercefoundry.domainlayer.sizechartgeneration.application.model.SizeChartGenerationRemoteFailure.Code;
import com.commercefoundry.domainlayer.sizechartgeneration.application.port.out.SizeChartGenerationAiPort;
import com.commercefoundry.domainlayer.sizechartgeneration.application.port.out.SizeChartGenerationAiPort.Attachment;
import com.commercefoundry.domainlayer.sizechartgeneration.application.port.out.SizeChartGenerationInputPort;
import com.commercefoundry.domainlayer.sizechartgeneration.application.port.out.SizeChartGenerationReceiptPort;
import com.commercefoundry.domainlayer.sizechartgeneration.application.port.out.query.SizeChartGenerationImageQueryResult;
import com.commercefoundry.domainlayer.sizechartgeneration.application.port.out.query.SizeChartGenerationInputQueryResult;
import com.commercefoundry.domainlayer.sizechartgeneration.application.port.out.query.SizeChartGenerationInputQueryResult.Image;
import com.commercefoundry.domainlayer.sizechartgeneration.application.service.processor.SizeChartGenerationJobProcessor;
import com.commercefoundry.domainlayer.sizechartgeneration.application.service.processor.SizeChartGenerationReceiptProcessor;
import com.commercefoundry.domainlayer.sizechartgeneration.application.service.processor.SizeChartGenerationResultProcessor;
import com.commercefoundry.domainlayer.sizechartgeneration.application.service.processor.SizeChartGenerationValidationProcessor;
import com.commercefoundry.domainlayer.sizechartgeneration.domain.model.SizeChartGenerationReceipt;
import com.commercefoundry.domainlayer.sizechartgeneration.domain.model.SizeChartImageGenerationCandidate;
import com.commercefoundry.domainlayer.sizechartgeneration.domain.model.SizeChartImageGenerationCandidate.Cell;
import com.commercefoundry.domainlayer.sizechartgeneration.domain.model.SizeChartImageGenerationCandidate.Row;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.global.messaging.JpaOutboxStore;
import com.commercefoundry.global.messaging.OutboxEntity;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.global.support.JobWorkerIdentity;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.publish.EventPublisher;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real job + outbox + receipt persistence; the IMAGE retry uses a synchronous worker with remote ports stubbed.
 *
 * <p>LOCK_TIMEOUT (#857): the losing registration blocks on the winner's uncommitted {@code uk_job_type_active_dedup_key} row. PostgreSQL waits
 * until the holder ends (bounded by the facade's 5s write transaction), so the loser only fails after the winner committed and its replay
 * sees the winning receipt. H2's default 1s lock wait turned a slow winner on a busy CI runner into a loser lock timeout before the commit,
 * so the replay found nothing and answered 503 instead of 409. 10s keeps the transaction timeout, not the lock wait, as the bound.
 */
@DataJpaTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:size-chart-registration;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "spring.datasource.username=sa",
    "spring.datasource.password=",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.properties.hibernate.default_schema=operations",
    "operations.size-chart-generation.enabled=true"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = SizeChartGenerationRegistrationH2Test.Config.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SizeChartGenerationRegistrationH2Test {
    private static final Instant NOW = Instant.parse("2026-11-07T00:00:00Z");
    private static final String HASH = "a".repeat(64);
    @Autowired
    private SizeChartGenerationInternalFacade facade;
    @Autowired
    private JobRepository jobs;
    @Autowired
    private JobRepositoryPort jobPort;
    @Autowired
    private OutboxRepository outbox;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private EntityManager entityManager;
    @MockitoSpyBean
    private SizeChartGenerationReceiptPort receipts;
    @Autowired
    private JobRegistrationProcessor registration;
    @Autowired
    private JobContextReadProcessor jobReader;
    @Autowired
    private SizeChartGenerationReceiptProcessor receiptProcessor;
    @Autowired
    private SizeChartGenerationResultProcessor resultProcessor;

    @Autowired
    private JobClaimProcessor claim;
    @Autowired
    private JobRunProcessor runs;
    @MockitoBean
    private Clock clock;
    @MockitoBean
    private JobResultFileProcessor resultFiles;

    @BeforeEach
    void clean() {
        when(clock.instant()).thenReturn(NOW);
        reset(receipts);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            entityManager.createQuery("delete from SizeChartGenerationReceiptEntity").executeUpdate();
            outbox.deleteAllInBatch();
            jobs.deleteAllInBatch();
        });
    }

    private SizeChartGenerationRegisterCommand command(long draftId, String hash) {
        return new SizeChartGenerationRegisterCommand(draftId, hash, 7, NOW.plusSeconds(60));
    }

    @Test
    void duplicateSameHashReturnsSameJobAndOneOutbox() {
        var command = command(10, HASH);
        var first = facade.register(command);
        assertThat(facade.register(command)).isEqualTo(first);
        assertThat(first.inputHash()).isEqualTo(HASH);
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(outbox.count()).isEqualTo(1);
        var receipt = new TransactionTemplate(transactionManager).execute(status -> receipts.findByDraftId(10).orElseThrow());
        assertThat(receipt).isEqualTo(new SizeChartGenerationReceipt(10, Long.parseLong(first.jobId()), HASH, 7, command.expiresAt()));
        var job = jobs.findById(receipt.jobId()).orElseThrow();
        assertThat(job.getType()).isEqualTo("SIZE_CHART_GENERATION");
        assertThat(job.getDedupKey()).isEqualTo("size-chart:10");
        assertThat(job.getPayloadJson()).isEqualTo("{\"draftId\":10,\"inputHash\":\"" + HASH + "\"}");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void imageRetryRevalidatesTheOriginalDraftInputOnTheSameJob(boolean changedOnRetry) throws Exception {
        long draftId = 17;
        var command = command(draftId, HASH);
        var registered = facade.register(command);
        long jobId = Long.parseLong(registered.jobId());
        var originalJob = jobPort.findById(jobId).orElseThrow();
        // 시도 여유를 남겨 해시 변경이 횟수 소진으로 종료되는 경우와 구분한다.
        assertThat(originalJob.maxAttempts()).isGreaterThan(2);
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 9, 8, 7};
        byte[] changedPng = png.clone();
        changedPng[changedPng.length - 1]++;
        var sha256 = MessageDigest.getInstance("SHA-256");
        String pngHash = HexFormat.of().formatHex(sha256.digest(png));
        String jpegHash = HexFormat.of().formatHex(sha256.digest(jpeg));
        String source = """
            {"mode":"IMAGE","images":[{"sha256":"%s","contentType":"image/png"},{"sha256":"%s","contentType":"image/jpeg"}]}
            """.formatted(pngHash, jpegHash);
        String template = "{\"unit\":\"CM\",\"columns\":[{\"id\":11,\"name\":\"Chest\"}]}";
        var input = mock(SizeChartGenerationInputPort.class);
        var ai = mock(SizeChartGenerationAiPort.class);
        when(input.getGenerationInput(draftId)).thenReturn(new SizeChartGenerationInputQueryResult(draftId, HASH, source, template, "IMAGE",
            List.of(new Image(0, pngHash, "image/png"), new Image(1, jpegHash, "image/jpeg"))));
        var imageReads = new ArrayList<Integer>();
        var reads = new AtomicInteger();
        doAnswer(call -> {
            int attempt = reads.incrementAndGet();
            Consumer<SizeChartGenerationImageQueryResult> receive = call.getArgument(3);
            imageReads.add(0);
            receive.accept(new SizeChartGenerationImageQueryResult(0, attempt == 2 && changedOnRetry ? changedPng : png));
            imageReads.add(1);
            if (attempt == 1) {
                throw new SizeChartGenerationRemoteFailure(Code.SIZE_CHART_INPUT_UNAVAILABLE, true);
            }
            receive.accept(new SizeChartGenerationImageQueryResult(1, jpeg));
            return null;
        }).when(input).readGenerationImages(eq(draftId), eq(List.of(0, 1)), eq(SizeChartGenerationValidationProcessor.MAX_IMAGE_BYTES), any());
        when(ai.generateFromImages(any(), eq(template), any(), eq(jobId), eq(2))).thenReturn(
            new SizeChartImageGenerationCandidate("CM", List.of(new Row("S", List.of(new Cell(11, BigDecimal.valueOf(40), false))))));

        var properties = JobFixtures.properties();
        var handler = new SizeChartGenerationJobProcessor(input, ai, new SizeChartGenerationValidationProcessor(JsonMapper.builder().build()));
        var worker = new JobWorkerFacade(claim, runs, new JobHandlerProcessor(JobFixtures.handlers(handler), properties), properties,
            Runnable::run, mock(TaskScheduler.class), clock, new JobWorkerIdentity("synthetic-worker"), resultFiles, mock(JobResultUploadProcessor.class));
        assertThat(worker.dispatch(jobId, 0, handler.type())).isEqualTo(JobDispatchResult.STARTED);
        var queued = jobPort.findById(jobId).orElseThrow();
        assertThat(queued.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(queued.attempt()).isOne();
        assertThat(queued.payloadJson()).isEqualTo(originalJob.payloadJson());
        assertThat(queued.errorCode()).isEqualTo("SIZE_CHART_INPUT_UNAVAILABLE");
        assertThat(queued.resultJson()).isNull();
        assertThat(facade.result(jobId).status()).isEqualTo("PENDING");
        verifyNoInteractions(ai);

        var retryRow = outbox.findAll().stream().filter(row -> row.getAvailableAt().isAfter(NOW)).findFirst().orElseThrow();
        var codec = new EventEnvelopeCodec(65536);
        var retry = codec.payload(codec.decode(retryRow.getPayload()), JobRunMessage.class);
        assertThat(outbox.count()).isEqualTo(2);
        assertThat(retryRow.getEventType()).isEqualTo(JobRunMessage.EVENT_TYPE);
        assertThat(retryRow.getAggregateType()).isEqualTo(JobRunMessage.AGGREGATE_TYPE);
        assertThat(retryRow.getAggregateId()).isEqualTo(registered.jobId());
        assertThat(retry).isEqualTo(new JobRunMessage(registered.jobId(), handler.type(), 1, queued.scheduledAt()));
        assertThat(retryRow.getAvailableAt()).isEqualTo(queued.scheduledAt());
        when(clock.instant()).thenReturn(retry.scheduledAt());

        assertThat(worker.dispatch(Long.parseLong(retry.jobId()), retry.attempt(), retry.type())).isEqualTo(JobDispatchResult.STARTED);
        var finished = jobPort.findById(jobId).orElseThrow();
        var result = facade.result(jobId);
        assertThat(finished.attempt()).isEqualTo(2);
        assertThat(finished.payloadJson()).isEqualTo(originalJob.payloadJson());
        assertThat(result.draftId()).isEqualTo(Long.toString(draftId));
        assertThat(result.jobId()).isEqualTo(registered.jobId());
        assertThat(result.inputHash()).isEqualTo(registered.inputHash());
        if (changedOnRetry) {
            assertThat(finished.status()).isEqualTo(JobStatus.FAILED);
            assertThat(finished.errorCode()).isEqualTo("SIZE_CHART_IMAGE_CHANGED");
            assertThat(result.failureCode()).isEqualTo("GENERATION_FAILED");
            assertThat(result.resultJson()).isNull();
            assertThat(imageReads).containsExactly(0, 1, 0);
            verifyNoInteractions(ai);
        } else {
            assertThat(finished.status()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(result.resultJson()).contains("\"columnId\":11", "\"value\":40");
            assertThat(imageReads).containsExactly(0, 1, 0, 1);
            var attachments = ArgumentCaptor.<List<Attachment>>captor();
            verify(ai).generateFromImages(any(), eq(template), attachments.capture(), eq(jobId), eq(2));
            assertThat(attachments.getValue()).satisfiesExactly(
                image -> assertThat(image.image().bytes()).containsExactly(png),
                image -> assertThat(image.image().bytes()).containsExactly(jpeg));
            verifyNoMoreInteractions(ai);
        }
        verify(input, times(2)).getGenerationInput(draftId);
        verify(input, times(2)).readGenerationImages(eq(draftId), eq(List.of(0, 1)),
            eq(SizeChartGenerationValidationProcessor.MAX_IMAGE_BYTES), any());
        verifyNoMoreInteractions(input);
        assertThat(facade.register(command)).isEqualTo(registered);
        assertThat(jobs.count()).isOne();
        assertThat(outbox.count()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-07T00:01:00.123456789Z", "2026-11-07T00:01:00.999999999Z"})
    void nanosRoundTripReplaysOriginalAndReloadedExpiry(String expiry) {
        Instant originalExpiry = Instant.parse(expiry);
        var original = new SizeChartGenerationRegisterCommand(10, HASH, 7, originalExpiry);
        var first = facade.register(original);
        var reloaded = new TransactionTemplate(transactionManager).execute(status -> receipts.findByDraftId(10).orElseThrow());
        assertThat(original.expiresAt()).isEqualTo(originalExpiry.truncatedTo(ChronoUnit.MICROS));
        assertThat(reloaded.expiresAt()).isEqualTo(original.expiresAt());
        assertThat(facade.register(original)).isEqualTo(first);
        assertThat(facade.register(new SizeChartGenerationRegisterCommand(10, HASH, 7, reloaded.expiresAt()))).isEqualTo(first);
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(outbox.count()).isEqualTo(1);
    }

    @Test
    void originalAndActuallyReloadedRequestsReplayConcurrentlyWithoutExtraJobOrOutbox() throws Exception {
        var original = new SizeChartGenerationRegisterCommand(10, HASH, 7, NOW.plusSeconds(60).plusNanos(123456789));
        var first = facade.register(original);
        var receipt = new TransactionTemplate(transactionManager).execute(status -> receipts.findByDraftId(10).orElseThrow());
        var reloaded = new SizeChartGenerationRegisterCommand(receipt.draftId(), receipt.inputHash(), receipt.requestedByMemberId(), receipt.expiresAt());
        CyclicBarrier start = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var originalReplay = executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return facade.register(original);
            });
            var reloadedReplay = executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return facade.register(reloaded);
            });
            assertThat(originalReplay.get(20, TimeUnit.SECONDS)).isEqualTo(first);
            assertThat(reloadedReplay.get(20, TimeUnit.SECONDS)).isEqualTo(first);
        }
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(outbox.count()).isEqualTo(1);
    }

    @Test
    void distinctMicrosecondExpiryStillConflicts() {
        var command = new SizeChartGenerationRegisterCommand(10, HASH, 7, NOW.plusSeconds(60).plusNanos(123456789));
        facade.register(command);
        var different = new SizeChartGenerationRegisterCommand(10, HASH, 7, command.expiresAt().plus(1, ChronoUnit.MICROS));
        assertThatThrownBy(() -> facade.register(different)).isInstanceOfSatisfying(SizeChartGenerationException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SizeChartGenerationErrorCode.INPUT_CONFLICT));
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(outbox.count()).isEqualTo(1);
    }

    @Test
    void conflictingHashReturns409AndLeavesOriginalUntouched() {
        var first = facade.register(command(10, HASH));
        assertThatThrownBy(() -> facade.register(command(10, "b".repeat(64))))
            .isInstanceOfSatisfying(SizeChartGenerationException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(SizeChartGenerationErrorCode.INPUT_CONFLICT));
        assertThat(facade.register(command(10, HASH))).isEqualTo(first);
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(outbox.count()).isEqualTo(1);
    }

    @Test
    void completedReplayRemainsStableEvenAfterExpiryAndWhenRegistrationDisabled() {
        var first = facade.register(command(10, HASH));
        long jobId = Long.parseLong(first.jobId());
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var job = jobPort.findById(jobId).orElseThrow();
            var running = jobPort.update(job.claim("test-worker", NOW, Duration.ofMinutes(5)));
            jobPort.update(running.succeed("{\"rows\":[]}", NOW.plusSeconds(1)));
        });
        var expiredClock = Clock.fixed(NOW.plusSeconds(120), ZoneOffset.UTC);
        var expiredReceiptProcessor = new SizeChartGenerationReceiptProcessor(receipts, resultProcessor, expiredClock);
        var replayFacade = new SizeChartGenerationInternalFacade(registration, jobReader, expiredReceiptProcessor, resultProcessor,
            new SizeChartGenerationInternalPresenter(), transactionManager, false);
        assertThat(replayFacade.register(command(10, HASH))).isEqualTo(first);
        assertThat(facade.result(jobId).status()).isEqualTo("SUCCEEDED");
        assertThat(facade.result(jobId).inputHash()).isEqualTo(HASH);
        assertThat(facade.result(jobId).resultJson()).isEqualTo("{\"rows\":[]}");
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(outbox.count()).isEqualTo(1);
    }

    @Test
    void changedActorOrExpiryCannotReplayEvenWithSameHash() {
        var first = facade.register(command(10, HASH));
        var changedActor = new SizeChartGenerationRegisterCommand(10, HASH, 8, NOW.plusSeconds(60));
        var changedExpiry = new SizeChartGenerationRegisterCommand(10, HASH, 7, NOW.plusSeconds(61));
        for (var changed : List.of(changedActor, changedExpiry)) {
            assertThatThrownBy(() -> facade.register(changed)).isInstanceOfSatisfying(SizeChartGenerationException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(SizeChartGenerationErrorCode.INPUT_CONFLICT));
        }
        assertThat(facade.register(command(10, HASH))).isEqualTo(first);
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(outbox.count()).isEqualTo(1);
    }

    @Test
    void expiredFirstRegistrationCreatesNothing() {
        var expired = new SizeChartGenerationRegisterCommand(10, HASH, 7, NOW);
        assertThatThrownBy(() -> facade.register(expired)).isInstanceOfSatisfying(SizeChartGenerationException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SizeChartGenerationErrorCode.EXPIRED));
        assertThat(jobs.count()).isZero();
        assertThat(outbox.count()).isZero();
    }

    @Test
    void disabledRegistrationCreatesNothing() {
        assertThatThrownBy(() -> disabled().register(command(10, HASH))).isInstanceOfSatisfying(SizeChartGenerationException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SizeChartGenerationErrorCode.UNAVAILABLE));
        assertThat(jobs.count()).isZero();
        assertThat(outbox.count()).isZero();
    }

    private SizeChartGenerationInternalFacade disabled() {
        return new SizeChartGenerationInternalFacade(registration, jobReader, receiptProcessor, resultProcessor,
            new SizeChartGenerationInternalPresenter(), transactionManager, false);
    }

    @Test
    void receiptFailureRollsBackFlushedJobAndOutboxThenAllowsRetry() {
        AtomicBoolean observedAllWrites = new AtomicBoolean();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            assertThat(jobs.count()).isEqualTo(1);
            assertThat(outbox.count()).isEqualTo(1);
            observedAllWrites.set(true);
            throw new DataIntegrityViolationException("synthetic receipt failure");
        }).when(receipts).insert(any());
        assertThatThrownBy(() -> facade.register(command(10, HASH))).isInstanceOfSatisfying(SizeChartGenerationException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SizeChartGenerationErrorCode.UNAVAILABLE));
        assertThat(observedAllWrites).isTrue();
        assertThat(jobs.count()).isZero();
        assertThat(outbox.count()).isZero();
        var missing = new TransactionTemplate(transactionManager).execute(status -> receipts.findByDraftId(10));
        assertThat(missing).isEmpty();
        reset(receipts);
        assertThat(facade.register(command(10, HASH)).jobId()).isNotBlank();
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(outbox.count()).isEqualTo(1);
    }

    @Test
    void simultaneousFirstRegistrationsReplayWinnerInFreshTransaction() throws Exception {
        race(command(10, HASH), command(10, HASH), false);
    }

    @Test
    void simultaneousDifferentHashesLeaveOneJobAndOne409() throws Exception {
        race(command(10, HASH), command(10, "b".repeat(64)), true);
    }

    /**
     * #857 CI failure path (run 46255819485: {@code first=INVALID_RESULT reads=2}): the winner commits job + receipt after the loser's empty
     * receipt read but before the loser's dedup lookup. The loser gets the winner's active job back ({@code created=false}) without any
     * unique violation, so it must re-read the receipt — 409 for a different input, the winner's registration for the same input.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void winnerCommittedBetweenLoserReceiptReadAndJobLookup(boolean differentInput) throws Exception {
        var winnerCommand = command(10, HASH);
        var loserCommand = command(10, differentInput ? "b".repeat(64) : HASH);
        AtomicBoolean interleaved = new AtomicBoolean();
        AtomicReference<SizeChartGenerationRegistrationResponse> winner = new AtomicReference<>();
        var executor = Executors.newSingleThreadExecutor();
        try {
            doAnswer(invocation -> {
                Object result = invocation.callRealMethod();
                if (interleaved.compareAndSet(false, true)) {
                    // The loser's write transaction has only read so far (no locks held), so the winner commits in its own thread.
                    winner.set(executor.submit(() -> facade.register(winnerCommand)).get(20, TimeUnit.SECONDS));
                }
                return result;
            }).when(receipts).findByDraftId(anyLong());
            Object loser = attempt(loserCommand);
            if (differentInput) {
                assertThat(loser).isEqualTo(SizeChartGenerationErrorCode.INPUT_CONFLICT);
            } else {
                assertThat(loser).isEqualTo(winner.get());
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(winner.get()).isNotNull();
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(outbox.count()).isEqualTo(1);
    }

    /**
     * #857 reproduction: the winner holds its uncommitted job row for longer than H2's default 1s lock wait before committing. The loser,
     * blocked on the same dedup key, must still see the committed winner and answer exactly one 409 — never a 503 from a lock timeout.
     * Only the first receipt insert can be the winner's (the loser is still blocked on the job insert), so only that call is delayed.
     */
    @Test
    void slowWinnerCommitStillLeavesLoserOne409() throws Exception {
        AtomicInteger inserts = new AtomicInteger();
        doAnswer(invocation -> {
            if (inserts.getAndIncrement() == 0) {
                Thread.sleep(1_500);
            }
            return invocation.callRealMethod();
        }).when(receipts).insert(any());
        race(command(10, HASH), command(10, "b".repeat(64)), true);
        assertThat(inserts.get()).isEqualTo(1);
    }

    @Test
    void simultaneousOriginalAndPersistencePrecisionRequestsReplaySameWinner() throws Exception {
        Instant expiry = NOW.plusSeconds(60).plusNanos(123456789);
        race(new SizeChartGenerationRegisterCommand(10, HASH, 7, expiry),
            new SizeChartGenerationRegisterCommand(10, HASH, 7, expiry.truncatedTo(ChronoUnit.MICROS)), false);
    }

    private void race(SizeChartGenerationRegisterCommand original, SizeChartGenerationRegisterCommand reloaded, boolean conflict) throws Exception {
        CyclicBarrier absentInBothTransactions = new CyclicBarrier(2);
        AtomicInteger reads = new AtomicInteger();
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            if (reads.getAndIncrement() < 2) {
                absentInBothTransactions.await(10, TimeUnit.SECONDS);
            }
            return result;
        }).when(receipts).findByDraftId(anyLong());
        try (var executor = Executors.newFixedThreadPool(2)) {
            long started = System.nanoTime();
            List<Callable<Object>> calls = List.of(() -> timed(original, started), () -> timed(reloaded, started));
            var tasks = calls.stream().map(executor::submit).toList();
            Object[] firstTimed = (Object[]) tasks.get(0).get(20, TimeUnit.SECONDS);
            Object[] secondTimed = (Object[]) tasks.get(1).get(20, TimeUnit.SECONDS);
            Object first = firstTimed[0];
            Object second = secondTimed[0];
            // #870 · #857: 경합 결과가 어긋나면 어느 경로였는지(둘 다 성공 · 둘 다 409 · 한쪽 503)와 각 호출의 끝난 시각을 실패 메시지에 남긴다.
            String outcome = "first=%s@%dms second=%s@%dms reads=%d jobs=%d outbox=%d".formatted(
                describe(first), (long) firstTimed[1], describe(second), (long) secondTimed[1], reads.get(), jobs.count(), outbox.count());
            // CI 는 단언 메시지를 로그에 싣지 않는다 — build.gradle onOutput 이 이 줄을 올린다(ID · 개인정보 없음).
            System.out.println("SIZE_CHART_RACE conflict=" + conflict + " " + outcome);
            if (conflict) {
                assertThat(List.of(first, second)).as(outcome)
                    .filteredOn(value -> value == SizeChartGenerationErrorCode.INPUT_CONFLICT).hasSize(1);
            } else {
                assertThat(first).isInstanceOf(
                    SizeChartGenerationRegistrationResponse.class);
                assertThat(first).isEqualTo(second);
            }
        }
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(outbox.count()).isEqualTo(1);
        assertThat(reads.get()).isGreaterThanOrEqualTo(3);
    }

    private Object[] timed(SizeChartGenerationRegisterCommand command, long started) {
        Object result = attempt(command);
        return new Object[] {result, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)};
    }

    private static String describe(Object result) {
        return result instanceof SizeChartGenerationRegistrationResponse response ? "registered(" + response.jobId() + ")" : String.valueOf(result);
    }

    private Object attempt(SizeChartGenerationRegisterCommand command) {
        try {
            return facade.register(command);
        } catch (SizeChartGenerationException exception) {
            return exception.getErrorCode();
        }
    }

    @Test
    void receiptIsInsertOnlyAndJobIdUnique() {
        facade.register(command(10, HASH));
        var tx = new TransactionTemplate(transactionManager);
        var receipt = tx.execute(status -> receipts.findByDraftId(10).orElseThrow());
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> receipts.insert(receipt))).isInstanceOf(DataIntegrityViolationException.class);
        var reusedJob = new SizeChartGenerationReceipt(11, receipt.jobId(), HASH, 7, receipt.expiresAt());
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> receipts.insert(reusedJob))).isInstanceOf(DataIntegrityViolationException.class);
        var missing = tx.execute(status -> receipts.findByDraftId(11));
        assertThat(missing).isEmpty();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableJpaAuditing
    @EntityScan(basePackageClasses = {JobEntity.class, OutboxEntity.class, SizeChartGenerationReceiptEntity.class})
    @EnableJpaRepositories(basePackageClasses = {JobRepository.class, OutboxRepository.class, SizeChartGenerationReceiptRepository.class})
    @Import({JobClaimProcessor.class, JobRunProcessor.class, JobRegistrationProcessor.class, JobRepositoryAdapter.class, JobDispatchEventAdapter.class, JpaOutboxStore.class,
        SizeChartGenerationReceiptRepositoryAdapter.class, JobContextReadProcessor.class, SizeChartGenerationReceiptProcessor.class,
        SizeChartGenerationResultProcessor.class, SizeChartGenerationInternalFacade.class, SizeChartGenerationInternalPresenter.class})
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
        JobMapper jobMapper() {
            return Mappers.getMapper(JobMapper.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        JobHandler sizeChartTestHandler() {
            return JobFixtures.handler("SIZE_CHART_GENERATION");
        }

        @Bean
        JobProperties jobProperties() {
            return JobFixtures.properties();
        }

        @Bean
        JobHandlerProcessor handlers(JobHandler handler, JobProperties properties) {
            return new JobHandlerProcessor(JobFixtures.handlers(handler), properties);
        }

        @Bean
        EventPublisher events(JpaOutboxStore store, Clock clock) {
            return new EventPublisher(() -> store, new EventEnvelopeCodec(65536), "operations-service", clock);
        }
    }
}
