package com.commercefoundry.domainlayer.job.application.service;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.commercefoundry.OperationsServiceApplication;
import com.commercefoundry.domainlayer.job.adapter.in.event.JobRunEventListener;
import com.commercefoundry.domainlayer.job.application.command.JobRegisterCommand;
import com.commercefoundry.domainlayer.job.application.info.JobDispatchResult;
import com.commercefoundry.domainlayer.job.application.port.in.JobRegisterUseCase;
import com.commercefoundry.domainlayer.job.application.port.in.JobWorkerUseCase;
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
import com.commercefoundry.security.support.TestKeys;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.TaskExecutor;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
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

@SpringBootTest(classes = {OperationsServiceApplication.class, JobKafkaPostgresContractTest.Fixtures.class}, properties = {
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
    private static final String BEFORE_ACK = "before-ack";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final TopicPartition SOURCE_PARTITION = new TopicPartition(TOPIC, 0);
    private static final TopicPartition DLT_PARTITION = new TopicPartition(DLT, 0);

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

        try (var admin = openAdmin(); var dlt = openDeadLetterConsumer()) {
            seekToDeadLetterEnd(dlt);
            long failedOffset = send(jobId, signal);
            var deadLetter = readDeadLetter(dlt, jobId, signal, failedOffset);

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
            assertThat(dlt.endOffsets(List.of(DLT_PARTITION))).containsEntry(DLT_PARTITION, deadLetter.offset() + 1);
        }
    }

    @Test
    void unacknowledgedSourceRecordCanDeadLetterAgainAfterConsumerReplacementAndRecoverAfterRestart() throws Exception {
        var primary = listeners.getListenerContainer("job-runner");
        var secondary = listeners.getListenerContainer(SECOND_LISTENER);
        var unavailable = new AtomicBoolean(true);
        long jobId = register();
        String signal = signalOf(jobId);
        Job queued = job(jobId);
        doAnswer(call -> {
            if (unavailable.get()) {
                throw new TransientDataAccessResourceException("synthetic claim outage across consumer replacement");
            }
            return call.callRealMethod();
        }).when(claims).claim(eq(jobId), eq(0), eq(TYPE), anyString(), any(Duration.class));

        try (var admin = openAdmin(); var dlt = openDeadLetterConsumer()) {
            seekToDeadLetterEnd(dlt);
            // 이전 정상 신호로 시작 오프셋을 확정한다. 여기부터 실패 원본 한 건만 발행한다.
            long previousJobId = register();
            long previousOffset = send(previousJobId, signalOf(previousJobId));
            awaitAcknowledged(admin, previousOffset);
            assertSucceededOnce(previousJobId);

            long failedOffset = send(jobId, signal);
            assertThat(failedOffset).isEqualTo(previousOffset + 1);
            var firstDeadLetter = readDeadLetter(dlt, jobId, signal, failedOffset);
            verify(claims, times(3)).claim(eq(jobId), eq(0), eq(TYPE), eq(primaryWorker.id()), any(Duration.class));
            assertSourceOffset(admin, failedOffset);
            assertThat(job(jobId)).isEqualTo(queued);
            assertThat(effectCount(jobId)).isZero();

            stopAndWait(primary);
            assertSourceOffset(admin, failedOffset);
            secondary.start();
            ContainerTestUtils.waitForAssignment(secondary, 1);
            assertThat(secondary.getAssignedPartitions()).containsExactly(SOURCE_PARTITION);
            var secondDeadLetter = readDeadLetter(dlt, jobId, signal, failedOffset);
            assertThat(secondDeadLetter.offset()).isEqualTo(firstDeadLetter.offset() + 1);
            verify(claims, times(3)).claim(eq(jobId), eq(0), eq(TYPE), eq(SECOND_WORKER_ID), any(Duration.class));
            assertThat(secondConsumer.submissions()).hasValue(0);
            assertThat(job(jobId)).isEqualTo(queued);
            assertThat(effectCount(jobId)).isZero();

            // 장애가 해소된 후에도 같은 원본 위치에서 받는다. 다음 정상 신호나 DLT 재발행은 필요 없다.
            stopAndWait(secondary);
            assertSourceOffset(admin, failedOffset);
            unavailable.set(false);
            primary.start();
            awaitAcknowledged(admin, failedOffset);
            assertSucceededOnce(jobId);
            verify(claims, times(4)).claim(eq(jobId), eq(0), eq(TYPE), eq(primaryWorker.id()), any(Duration.class));
            assertThat(job(jobId).workerId()).isEqualTo(primaryWorker.id());
            assertThat(admin.listOffsets(Map.of(SOURCE_PARTITION, OffsetSpec.latest())).partitionResult(SOURCE_PARTITION).get(5, SECONDS).offset())
                .as("source log end after consuming the original record").isEqualTo(failedOffset + 1);
            assertThat(dlt.endOffsets(List.of(DLT_PARTITION))).containsEntry(DLT_PARTITION, secondDeadLetter.offset() + 1);
        } finally {
            secondary.stop();
            primary.start();
        }
    }

    @Test
    void freshJvmReplaysUncommittedSignalsAndDoesNotRepeatACommittedEffect(@TempDir Path directory) throws Exception {
        var primary = listeners.getListenerContainer("job-runner");
        long baseline = register();
        long failed = register();
        long completed = register();
        Job queued = job(failed);
        String failedSignal = signalOf(failed);
        try (var admin = openAdmin(); var dlt = openDeadLetterConsumer()) {
            stopAndWait(primary);
            installClaimFailure(failed);
            seekToDeadLetterEnd(dlt);
            long failedOffset;
            long completedOffset;
            long deadLetterEnd;
            long firstPid;
            String completedWorker;
            try (var first = startWorker(directory, "first", completed, 2)) {
                firstPid = first.process().pid();
                awaitAssignment(admin, first);
                long baselineOffset = send(baseline, signalOf(baseline));
                awaitAcknowledged(admin, baselineOffset);
                assertSucceededOnce(baseline);
                assertThat(job(baseline).workerId()).contains(":" + firstPid + ":");

                failedOffset = send(failed, failedSignal);
                assertThat(failedOffset).isEqualTo(baselineOffset + 1);
                deadLetterEnd = readDeadLetter(dlt, failed, failedSignal, failedOffset).offset() + 1;
                assertThat(jdbc.queryForObject("select last_value from operations.r64_claim_failures", Long.class)).isEqualTo(3);
                assertThat(job(failed)).isEqualTo(queued);
                assertThat(effectCount(failed)).isZero();

                completedOffset = send(completed, signalOf(completed));
                assertThat(completedOffset).isEqualTo(failedOffset + 1);
                await().atMost(TIMEOUT).until(() -> Files.isRegularFile(directory.resolve(BEFORE_ACK)));
                assertSucceededOnce(completed);
                completedWorker = job(completed).workerId();
                assertThat(completedWorker).contains(":" + firstPid + ":");
                assertSourceOffset(admin, failedOffset);
                first.requireAlive();
            }
            // 첫 JVM은 ACK 없이 종료됐다. 장애를 제거하고 Kafka에 남은 두 원본만 인계한다.
            assertSourceOffset(admin, failedOffset);
            jdbc.execute("drop trigger r64_claim_failure on operations.job");
            try (var second = startWorker(directory, "second", 0, 3)) {
                assertThat(second.process().pid()).isNotEqualTo(firstPid);
                awaitAssignment(admin, second);
                awaitAcknowledged(admin, completedOffset);
                assertSucceededOnce(failed);
                assertThat(job(failed).workerId()).contains(":" + second.process().pid() + ":");
                assertSucceededOnce(completed);
                assertThat(job(completed).workerId()).isEqualTo(completedWorker);

                assertThat(admin.listOffsets(Map.of(SOURCE_PARTITION, OffsetSpec.latest()))
                    .partitionResult(SOURCE_PARTITION).get(5, SECONDS).offset()).isEqualTo(completedOffset + 1);
                assertThat(dlt.endOffsets(List.of(DLT_PARTITION))).containsEntry(DLT_PARTITION, deadLetterEnd);
            }
        } finally {
            try {
                jdbc.execute("drop trigger if exists r64_claim_failure on operations.job");
                jdbc.execute("drop function if exists operations.r64_reject_claim()");
                jdbc.execute("drop sequence if exists operations.r64_claim_failures");
            } finally {
                primary.start();
            }
        }
    }

    private void installClaimFailure(long jobId) {
        // 시퀀스는 실패한 선점 트랜잭션이 롤백돼도 시도 횟수를 보존한다.
        jdbc.execute("create sequence operations.r64_claim_failures");
        jdbc.execute("""
            create function operations.r64_reject_claim() returns trigger language plpgsql as $$
            begin
                perform nextval('operations.r64_claim_failures');
                raise exception 'synthetic claim outage' using errcode = '40001';
            end
            $$
            """);
        jdbc.execute("""
            create trigger r64_claim_failure before update on operations.job
            for each row when (old.id = %d and old.status = 'QUEUED' and new.status = 'RUNNING')
            execute function operations.r64_reject_claim()
            """.formatted(jobId));
    }

    private static ForkedWorker startWorker(Path directory, String name, long pauseBeforeAck, int snowflakeWorker) throws IOException {
        Path classpathFile = Path.of(Objects.requireNonNull(System.getProperty("operations.test.jobWorkerClasspath"),
            "Gradle test runtime classpath file"));
        String classpath = Files.readString(classpathFile);
        if (classpath.contains("\n") || classpath.contains("\r")) {
            throw new IllegalStateException("Gradle test runtime classpath must occupy one line");
        }
        String escapedClasspath = classpath.replace('\\', '/').replace("\"", "\\\"");
        Path args = directory.resolve(name + ".args");
        Files.writeString(args, "-cp\n\"" + escapedClasspath + "\"\n" + WorkerProcess.class.getName(),
            Charset.forName(System.getProperty("native.encoding", "UTF-8")));
        var java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path output = directory.resolve(name + ".log");
        var builder = new ProcessBuilder(java.toString(), "-Xmx512m", "-XX:ActiveProcessorCount=2", "@" + args)
            .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(output.toFile());
        var environment = builder.environment();
        environment.clear();
        environment.put("SPRING_DATASOURCE_URL", POSTGRES.getJdbcUrl());
        environment.put("SPRING_DATASOURCE_USERNAME", POSTGRES.getUsername());
        environment.put("SPRING_DATASOURCE_PASSWORD", POSTGRES.getPassword());
        environment.put("SPRING_KAFKA_BOOTSTRAP_SERVERS", KAFKA.getBootstrapServers());
        environment.put("JWT_PUBLIC_KEY", TestKeys.publicKeyLine(TestKeys.CURRENT));
        environment.put("INTERNAL_JWT_SECRET", TestServiceTokens.secretLine(TestServiceTokens.SECRET));
        environment.put("PAUSE_BEFORE_ACK", Long.toString(pauseBeforeAck));
        environment.put("SNOWFLAKE_WORKER_ID", Integer.toString(snowflakeWorker));
        return new ForkedWorker(builder.start(), output);
    }

    private static void awaitAssignment(Admin admin, ForkedWorker worker) {
        await().atMost(Duration.ofSeconds(90)).untilAsserted(() -> {
            worker.requireAlive();
            var group = admin.describeConsumerGroups(List.of(GROUP)).describedGroups().get(GROUP).get(5, SECONDS);
            assertThat(group.members()).singleElement()
                .satisfies(member -> {
                    assertThat(member.clientId()).startsWith("r64-fork-" + worker.process().pid() + "-");
                    assertThat(member.assignment().topicPartitions()).containsExactly(SOURCE_PARTITION);
                });
        });
    }

    private record ForkedWorker(Process process, Path output) implements AutoCloseable {
        void requireAlive() {
            if (!process.isAlive()) {
                try (var lines = Files.lines(output)) {
                    var frames = lines.filter(line -> line.matches("\\s*at [a-zA-Z0-9_.$]+\\([^)]*:[0-9]+\\)"))
                        .limit(15).map(String::strip).toList();
                    throw new IllegalStateException("작업 JVM 종료 코드 " + process.exitValue() + ": " + frames);
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            }
        }

        @Override
        public void close() throws InterruptedException {
            process.destroyForcibly();
            assertThat(process.waitFor(15, SECONDS)).as("합성 작업 JVM %s 종료", process.pid()).isTrue();
        }
    }

    public static final class WorkerProcess {
        public static void main(String[] args) {
            new SpringApplicationBuilder(OperationsServiceApplication.class, WorkerFixtures.class).run(
                "--spring.profiles.active=test", "--server.port=0", "--server.address=127.0.0.1",
                "--spring.jpa.hibernate.ddl-auto=validate", "--spring.cloud.discovery.enabled=false",
                "--eureka.client.enabled=false", "--ai.enabled=false", "--storage.enabled=false",
                "--commerce.messaging.enabled=true", "--commerce.messaging.namespace=r64.test",
                "--commerce.messaging.outbox.relay.enabled=false", "--commerce.messaging.retry.attempts=3",
                "--commerce.messaging.retry.initial-backoff=10ms", "--commerce.messaging.retry.max-backoff=50ms",
                "--operations.jobs.worker.enabled=true", "--operations.jobs.planner.enabled=false",
                "--operations.jobs.worker.default-lease=30s", "--operations.jobs.worker.default-max-run-duration=2m",
                "--spring.kafka.consumer.client-id=r64-fork-" + ProcessHandle.current().pid(),
                "--spring.kafka.consumer.properties[session.timeout.ms]=10000",
                "--spring.kafka.consumer.properties[heartbeat.interval.ms]=2000");
        }
    }

    @TestConfiguration
    static class WorkerFixtures {
        @Bean
        EffectHandler effectHandler(JdbcTemplate jdbc) {
            return new EffectHandler(jdbc);
        }

        @Bean
        @Primary
        JobWorkerUseCase pauseBeforeAcknowledgment(JobWorkerFacade worker, @Value("${PAUSE_BEFORE_ACK}") long pausedJob) {
            return new JobWorkerUseCase() {
                @Override
                public JobDispatchResult dispatch(long jobId, int attempt, String type) {
                    var result = worker.dispatch(jobId, attempt, type);
                    if (jobId == pausedJob && result.outcome() == JobDispatchResult.Outcome.STARTED) {
                        // 실제 워커의 실행은 계속하되 리스너에 반환하지 않아 Kafka ACK를 막는다.
                        try {
                            Files.createFile(Path.of(BEFORE_ACK));
                            new CountDownLatch(1).await(120, SECONDS);
                        } catch (IOException exception) {
                            throw new UncheckedIOException(exception);
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                        }
                        throw new IllegalStateException("synthetic ACK gate ended before worker termination");
                    }
                    return result;
                }

                @Override
                public void resume() {
                    worker.resume();
                }

                @Override
                public void shutdown() {
                    worker.shutdown();
                }
            };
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

    private static KafkaConsumer<String, String> openDeadLetterConsumer() {
        return new KafkaConsumer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers(), "enable.auto.commit", false),
            new StringDeserializer(), new StringDeserializer());
    }

    private static void seekToDeadLetterEnd(KafkaConsumer<String, String> dlt) {
        // 같은 브로커에 남은 다른 시험의 DLT를 건너뛴다. 새 신호를 보내기 전에 위치를 확정한다.
        dlt.assign(List.of(DLT_PARTITION));
        dlt.seek(DLT_PARTITION, dlt.endOffsets(List.of(DLT_PARTITION)).get(DLT_PARTITION));
    }

    private static ConsumerRecord<String, String> readDeadLetter(KafkaConsumer<String, String> dlt, long jobId, String signal, long sourceOffset) {
        var deadLetter = KafkaTestUtils.getSingleRecord(dlt, DLT, TIMEOUT);
        assertThat(deadLetter.key()).isEqualTo(Long.toString(jobId));
        assertThat(deadLetter.value()).isEqualTo(signal);
        assertThat(new String(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_TOPIC).value(), StandardCharsets.UTF_8)).isEqualTo(TOPIC);
        assertThat(ByteBuffer.wrap(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_PARTITION).value()).getInt()).isZero();
        assertThat(ByteBuffer.wrap(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_OFFSET).value()).getLong()).isEqualTo(sourceOffset);
        return deadLetter;
    }

    private static void stopAndWait(MessageListenerContainer container) throws InterruptedException {
        var stopped = new CountDownLatch(1);
        container.stop(stopped::countDown);
        assertThat(stopped.await(TIMEOUT.toSeconds(), SECONDS)).as("consumer container stopped").isTrue();
    }

    private static void awaitAcknowledged(Admin admin, long offset) {
        await().atMost(TIMEOUT).untilAsserted(() -> assertSourceOffset(admin, offset + 1));
    }

    private static void assertSourceOffset(Admin admin, long expected) throws Exception {
        var offsets = admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata().get(5, SECONDS);
        assertThat(offsets.get(SOURCE_PARTITION)).isNotNull();
        assertThat(offsets.get(SOURCE_PARTITION).offset()).as("committed next offset for %s", SOURCE_PARTITION).isEqualTo(expected);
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
