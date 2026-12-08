package com.commercefoundry.domainlayer.job.application.service;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.job.adapter.in.event.JobRunEventListener;
import com.commercefoundry.domainlayer.job.application.command.JobRegisterCommand;
import com.commercefoundry.domainlayer.job.application.port.in.JobRegisterUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultUploadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.global.support.JobWorkerIdentity;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.support.MessagingKafkaContainers;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.TaskExecutor;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "commerce.messaging.enabled=true", "commerce.messaging.namespace=r64.test",
    "commerce.messaging.outbox.relay.enabled=false", "commerce.messaging.retry.attempts=3",
    "commerce.messaging.retry.initial-backoff=10ms", "commerce.messaging.retry.max-backoff=50ms",
    "operations.jobs.worker.default-lease=30s", "operations.jobs.worker.default-max-run-duration=2m"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class JobKafkaPostgresContractTest {

    private static final String TOPIC = "r64.test.operations.job-run";
    private static final String DLT = TOPIC + ".dlt";
    private static final String GROUP = "r64.test.operations.job-runner";
    private static final String SECOND_LISTENER = "r64-second-job-runner";
    private static final String SECOND_WORKER_ID = "r64-test-secondary";
    private static final String TYPE = "R64_SYNTHETIC";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final TopicPartition SOURCE_PARTITION = new TopicPartition(TOPIC, 0);

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");
    @Container
    static final KafkaContainer KAFKA = MessagingKafkaContainers.kafka();

    @DynamicPropertySource
    static void brokerProperties(DynamicPropertyRegistry registry) throws Exception {
        try (var admin = openAdmin()) {
            admin.createTopics(List.of(new NewTopic(TOPIC, 1, (short) 1), new NewTopic(DLT, 1, (short) 1))).all().get(20, SECONDS);
        }
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired private KafkaListenerEndpointRegistry listeners;
    @Autowired private KafkaTemplate<String, String> kafka;
    @Autowired private JobRegisterUseCase registration;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private OutboxRepository outbox;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JobWorkerIdentity primaryWorker;
    @Autowired private SecondaryConsumer secondConsumer;
    @Autowired private EffectHandler effects;
    @MockitoSpyBean private JobClaimProcessor claims;

    @BeforeEach
    void prepare() {
        // 격리된 테스트 DB에만 쓰며, 중복 효과를 숨기지 않도록 작업 키에 유니크 제약을 두지 않는다.
        jdbc.execute("create table if not exists operations.r64_job_effect (job_id bigint not null)");
        ContainerTestUtils.waitForAssignment(listeners.getListenerContainer("job-runner"), 1);
        assertThat(listeners.getListenerContainer(SECOND_LISTENER).isRunning()).isFalse();
    }

    @Test
    void sameSignalReachesAnotherConsumerWhileTheOriginalWorkerIsStillRunning() throws Exception {
        var primary = listeners.getListenerContainer("job-runner");
        var secondary = listeners.getListenerContainer(SECOND_LISTENER);
        var release = new CountDownLatch(1);
        long jobId = register();
        String signal = signalOf(jobId);
        try (var admin = openAdmin()) {
            effects.releaseNext.set(release);
            long initial = send(jobId, signal);
            awaitAcknowledged(admin, initial);
            await().atMost(TIMEOUT).untilAsserted(() -> assertThat(effectCount(jobId)).isEqualTo(1));
            assertThat(job(jobId).status()).isEqualTo(JobStatus.RUNNING);
            assertThat(job(jobId).workerId()).isEqualTo(primaryWorker.id());

            // 작업 스레드와 lease는 유지하고 소비자만 멈춰 같은 그룹의 파티션을 넘긴다.
            primary.stop();
            secondary.start();
            ContainerTestUtils.waitForAssignment(secondary, 1);
            assertThat(secondary.getAssignedPartitions()).containsExactly(SOURCE_PARTITION);
            awaitAcknowledged(admin, send(jobId, signal));
            verify(claims).claim(eq(jobId), eq(0), eq(TYPE), eq(SECOND_WORKER_ID), any(Duration.class));
            assertThat(secondConsumer.submissions()).hasValue(0);
            assertThat(job(jobId).status()).isEqualTo(JobStatus.RUNNING);
            assertThat(job(jobId).workerId()).isEqualTo(primaryWorker.id());
            assertThat(effectCount(jobId)).isEqualTo(1);

            release.countDown();
            assertSucceededOnce(jobId);
            assertThat(job(jobId).workerId()).isEqualTo(primaryWorker.id());
        } finally {
            effects.releaseNext.compareAndSet(release, null);
            release.countDown();
            secondary.stop();
            primary.start();
        }
    }

    @Test
    void retryableClaimFailureLeavesOneReplayableDeadLetterWithoutExecutingTheJob() throws Exception {
        long jobId = register();
        String signal = signalOf(jobId);
        var unavailable = new AtomicBoolean(true);
        var failedClaims = new AtomicInteger();
        doAnswer(call -> {
            if (unavailable.get()) {
                failedClaims.incrementAndGet();
                throw new TransientDataAccessResourceException("synthetic claim outage");
            }
            return call.callRealMethod();
        }).when(claims).claim(eq(jobId), eq(0), eq(TYPE), anyString(), any(Duration.class));

        var dltPartition = new TopicPartition(DLT, 0);
        try (var admin = openAdmin(); var dlt = new KafkaConsumer<>(Map.of(
            "bootstrap.servers", KAFKA.getBootstrapServers(), "enable.auto.commit", false), new StringDeserializer(), new StringDeserializer())) {
            dlt.assign(List.of(dltPartition));
            dlt.seekToBeginning(List.of(dltPartition));
            long failedOffset = send(jobId, signal);
            var deadLetter = KafkaTestUtils.getSingleRecord(dlt, DLT, TIMEOUT);
            assertThat(deadLetter.key()).isEqualTo(Long.toString(jobId));
            assertThat(deadLetter.value()).isEqualTo(signal);
            assertThat(new String(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_TOPIC).value(), StandardCharsets.UTF_8)).isEqualTo(TOPIC);
            assertThat(ByteBuffer.wrap(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_PARTITION).value()).getInt()).isZero();
            assertThat(ByteBuffer.wrap(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_OFFSET).value()).getLong()).isEqualTo(failedOffset);

            // 같은 파티션의 다음 신호가 처리된 뒤 대기 상태를 확인해, 실패 원본의 재소비와 수동 재전송을 구분한다.
            long nextJobId = register();
            awaitAcknowledged(admin, send(nextJobId, signalOf(nextJobId)));
            assertSucceededOnce(nextJobId);
            assertThat(failedClaims).hasValue(3);
            assertThat(job(jobId).status()).isEqualTo(JobStatus.QUEUED);
            assertThat(job(jobId).attempt()).isZero();
            assertThat(effectCount(jobId)).isZero();

            unavailable.set(false);
            // 운영자 수동 복구를 합성 브로커에서 재현한다. 기존 키와 봉투를 그대로 사용한다.
            awaitAcknowledged(admin, send(jobId, deadLetter.value()));
            assertSucceededOnce(jobId);
            assertThat(failedClaims).hasValue(3);
            assertThat(dlt.endOffsets(List.of(dltPartition))).containsEntry(dltPartition, deadLetter.offset() + 1);
        }
    }

    private long register() {
        return registration.register(JobRegisterCommand.now(TYPE, "{}", null)).jobId();
    }

    private String signalOf(long jobId) {
        return outbox.findAll().stream().filter(row -> row.getAggregateId().equals(Long.toString(jobId)))
            .findFirst().orElseThrow().getPayload();
    }

    private long send(long jobId, String signal) throws Exception {
        return kafka.send(TOPIC, Long.toString(jobId), signal).get(10, SECONDS).getRecordMetadata().offset();
    }

    private Job job(long jobId) {
        return jobs.findById(jobId).orElseThrow();
    }

    private long effectCount(long jobId) {
        return jdbc.queryForObject("select count(*) from operations.r64_job_effect where job_id = ?", Long.class, jobId);
    }

    private void assertSucceededOnce(long jobId) {
        await().atMost(TIMEOUT).untilAsserted(() -> assertThat(job(jobId).status()).isEqualTo(JobStatus.SUCCEEDED));
        assertThat(job(jobId).attempt()).isEqualTo(1);
        assertThat(effectCount(jobId)).isEqualTo(1);
    }

    private static Admin openAdmin() {
        return Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()));
    }

    private static void awaitAcknowledged(Admin admin, long offset) {
        await().atMost(TIMEOUT).untilAsserted(() -> {
            var offsets = admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata().get(5, SECONDS);
            assertThat(offsets.get(SOURCE_PARTITION)).isNotNull();
            assertThat(offsets.get(SOURCE_PARTITION).offset()).isEqualTo(offset + 1);
        });
    }

    @TestConfiguration
    static class Fixtures {
        @Bean
        EffectHandler effectHandler(JdbcTemplate jdbc) {
            return new EffectHandler(jdbc);
        }

        @Bean
        SecondaryConsumer secondaryConsumer(JobClaimProcessor claim, JobRunProcessor run, JobHandlerProcessor handlers,
            JobProperties properties, @Qualifier("jobWorkerTaskExecutor") TaskExecutor executor,
            @Qualifier("jobLeaseTaskScheduler") TaskScheduler scheduler, Clock clock, JobResultFileProcessor files,
            JobResultUploadProcessor uploads, EventEnvelopeCodec codec) {
            var submissions = new AtomicInteger();
            TaskExecutor secondaryExecutor = task -> {
                submissions.incrementAndGet();
                executor.execute(task);
            };
            var worker = new JobWorkerFacade(claim, run, handlers, properties, secondaryExecutor, scheduler, clock,
                new JobWorkerIdentity(SECOND_WORKER_ID), files, uploads);
            return new SecondaryConsumer(new JobRunEventListener(worker, codec), submissions);
        }
    }

    record SecondaryConsumer(JobRunEventListener delegate, AtomicInteger submissions) {
        @KafkaListener(id = SECOND_LISTENER, topics = TOPIC, groupId = GROUP, autoStartup = "false",
            containerPostProcessor = "jobRunContainerPostProcessor")
        public void onJobRun(String value, Acknowledgment ack) {
            delegate.onJobRun(value, ack);
        }
    }

    static class EffectHandler implements JobHandler {
        private final JdbcTemplate jdbc;
        private final AtomicReference<CountDownLatch> releaseNext = new AtomicReference<>();

        EffectHandler(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public String type() {
            return TYPE;
        }

        @Override
        public AdminPermission permission() {
            return AdminPermission.REPORT_READ;
        }

        @Override
        public JobOutcome execute(JobExecution execution) {
            jdbc.update("insert into operations.r64_job_effect(job_id) values (?)", execution.jobId());
            var release = releaseNext.getAndSet(null);
            if (release != null) {
                try {
                    if (!release.await(60, SECONDS)) {
                        throw new IllegalStateException("synthetic worker gate timed out");
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("synthetic worker gate interrupted", exception);
                }
            }
            return JobOutcome.empty();
        }
    }
}
