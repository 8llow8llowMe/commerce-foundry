package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightInputProcessor.MAX_BYTES;
import static com.commercefoundry.security.principal.AdminPermission.CATALOG_READ;
import static com.commercefoundry.security.principal.AdminPermission.REPORT_READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.info.JobDispatchResult;
import com.commercefoundry.domainlayer.job.application.port.in.JobWorkerUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.support.FakeJobResultStorage;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24PreflightRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24PreflightAdminUseCase;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24PreflightSourcePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24TargetCategoryQueryPort;
import com.commercefoundry.domainlayer.migration.application.service.Cafe24PreflightSourceEvidenceFacade;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor.Evidence;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor.PlanRecheck;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Approval;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.ImageMapping;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Mappings;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Plan;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "commerce.messaging.enabled=false",
    "operations.jobs.worker.enabled=false",
    "operations.jobs.planner.enabled=false",
    "operations.jobs.result-file.cleanup-initial-delay=1d",
    "operations.jobs.result-file.cleanup-delay=1d"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class Cafe24PlanSourceIsolationPostgresTest {

    private static final Instant NOW = Instant.parse("2026-12-09T01:00:00Z");
    private static final Instant OLD_EXPIRY = NOW.plus(Duration.ofMinutes(30));
    private static final long OWNER = 47L;
    private static final String PRODUCT_KEY = "P00000001";
    private static final long CATEGORY = 42L;
    private static final String TYPE = Cafe24ProductPreflightJobProcessor.TYPE;
    private static final Cafe24PreflightEncoding ENCODING = Cafe24PreflightEncoding.UTF_8;
    private static final Set<AdminPermission> READ = Set.of(CATALOG_READ, REPORT_READ);
    private static final String PRODUCTS = "productCode,name,salePrice\nP00000001,합성 상품,39000\n";
    private static final String SKUS = "productCode,skuCode,색상,크기,priceDelta,saleStatus\nP00000001,SYN-A1,파랑,소,-2000,ON_SALE\n";
    private static final Mappings MAPPINGS = new Mappings(7L, 8L, Map.of(PRODUCT_KEY, "SYN-CATEGORY"),
        Map.of("SYN-CATEGORY", CATEGORY), Map.of(PRODUCT_KEY, new ImageMapping(Set.of(), Map.of())));

    @Container
    @ServiceConnection
    private static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private Cafe24PreflightAdminUseCase registration;
    @Autowired private Cafe24PreflightSourceEvidenceFacade plans;
    @Autowired private Cafe24ValidatedImportPlanProcessor planner;
    @Autowired private JobWorkerUseCase worker;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JobResultFileProcessor files;
    @Autowired private ObjectMapper mapper;
    @Autowired private FakeJobResultStorage reportStorage;
    @MockitoBean private Cafe24PreflightSourcePort sources;
    @MockitoBean private Cafe24TargetCategoryQueryPort categories;
    @MockitoBean private Clock clock;
    @MockitoBean(name = "jobWorkerTaskExecutor") private ThreadPoolTaskExecutor executor;

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW);
        reportStorage.reset();
        when(categories.findExistingCategoryIds(List.of(CATEGORY))).thenReturn(Set.of(CATEGORY));
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(executor).execute(any(Runnable.class));
    }

    @ParameterizedTest(name = "상품 원본만 교체: {0}")
    @ValueSource(booleans = {true, false})
    void isolatesPlansWhenOnlyOneSourceIsReplaced(boolean replaceProduct) {
        Instant oldIssuedAt = OLD_EXPIRY.minus(Duration.ofHours(24));
        Instant freshIssuedAt = NOW.minus(Duration.ofHours(1));
        var original = new Pair(
            source(replaceProduct ? oldIssuedAt : freshIssuedAt, 1, PRODUCTS),
            source(replaceProduct ? freshIssuedAt : oldIssuedAt, 2, SKUS));
        var replacement = replaceProduct
            ? new Pair(source(freshIssuedAt, 3, PRODUCTS.replace("39000", "40000")), original.sku())
            : new Pair(original.product(), source(freshIssuedAt, 4, SKUS.replace("SYN-A1", "SYN-B1").replace("-2000", "-3000")));
        String key = "synthetic-preflight-" + replaceProduct;
        var command = original.command(key);
        long originalId = register(command);
        var initial = job(originalId);
        assertThat(payload(initial)).isEqualTo(original.payload());

        clearInvocations(sources);
        assertMigrationError(() -> register(replacement.command(key)), MigrationErrorCode.REQUEST_KEY_CONFLICT);
        verify(sources).requireConfigured();
        verifyNoMoreInteractions(sources);
        long replacementId = register(replacement.command(key + "-new"));
        assertThat(replacementId).isNotEqualTo(originalId);
        assertThat(payload(job(replacementId))).isEqualTo(replacement.payload());
        assertThat(job(originalId)).isEqualTo(initial);

        when(sources.read(OWNER, original.sku().id(), MAX_BYTES, original.sku().tag()))
            .thenThrow(new MigrationException(MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE))
            .thenReturn(original.sku().bytes());
        clearInvocations(sources);
        dispatch(initial);
        var retry = job(originalId);
        assertThat(retry.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(retry.errorCode()).isEqualTo(MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE.getCode());
        assertThat(retry.attempt()).isEqualTo(1);
        assertThat(payload(retry)).isEqualTo(original.payload());
        assertThat(attachmentAttempts(originalId)).isEmpty();
        verify(sources).read(OWNER, original.product().id(), MAX_BYTES, original.product().tag());
        verify(sources).read(OWNER, original.sku().id(), MAX_BYTES, original.sku().tag());
        verifyNoMoreInteractions(sources);

        clearInvocations(sources);
        assertThat(register(command)).isEqualTo(originalId);
        assertThat(job(originalId)).isEqualTo(retry);
        verify(sources).requireConfigured();
        verifyNoMoreInteractions(sources);

        when(clock.instant()).thenReturn(retry.scheduledAt());
        clearInvocations(sources);
        dispatch(retry);
        verify(sources).read(OWNER, original.product().id(), MAX_BYTES, original.product().tag());
        verify(sources).read(OWNER, original.sku().id(), MAX_BYTES, original.sku().tag());
        verifyNoMoreInteractions(sources);
        clearInvocations(sources);
        dispatch(job(replacementId));
        verify(sources).read(OWNER, replacement.product().id(), MAX_BYTES, replacement.product().tag());
        verify(sources).read(OWNER, replacement.sku().id(), MAX_BYTES, replacement.sku().tag());
        verifyNoMoreInteractions(sources);

        var originalFile = files.downloadable(originalId);
        var replacementFile = files.downloadable(replacementId);
        assertThat(originalFile.jobId()).isEqualTo(originalId);
        assertThat(originalFile.attempt()).isEqualTo(2);
        assertThat(replacementFile.jobId()).isEqualTo(replacementId);
        assertThat(replacementFile.attempt()).isEqualTo(1);
        assertThat(originalFile.id()).isNotEqualTo(replacementFile.id());
        assertThat(attachmentAttempts(originalId)).containsExactly(2);
        assertThat(attachmentAttempts(replacementId)).containsExactly(1);
        assertThat(reportStorage.puts).isEqualTo(2);
        assertThat(jdbc.queryForList("select id from operations.job where type = ? and dedup_key in (?, ?)",
            Long.class, TYPE, initial.dedupKey(), job(replacementId).dedupKey())).containsExactlyInAnyOrder(originalId, replacementId);

        var first = approved(originalId, original, 37_000L, "SYN-A1");
        var second = approved(replacementId, replacement, replaceProduct ? 38_000L : 36_000L, replaceProduct ? "SYN-A1" : "SYN-B1");
        if (replaceProduct) {
            assertThat(first.plan().source().productSha256()).isNotEqualTo(second.plan().source().productSha256());
            assertThat(first.plan().source().skuSha256()).isEqualTo(second.plan().source().skuSha256());
        } else {
            assertThat(first.plan().source().productSha256()).isEqualTo(second.plan().source().productSha256());
            assertThat(first.plan().source().skuSha256()).isNotEqualTo(second.plan().source().skuSha256());
        }

        clearInvocations(sources, categories);
        assertMigrationError(() -> recheck(replacementId, first.evidence(), second.request()), MigrationErrorCode.IMPORT_PLAN_STALE);
        assertMigrationError(() -> recheck(replacementId, second.evidence(), first.request()), MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(sources, categories);
        var wrongPreviousPlan = new PlanRecheck(first.plan(), second.approval(), MAPPINGS);
        assertMigrationError(() -> recheck(replacementId, second.evidence(), wrongPreviousPlan), MigrationErrorCode.TARGET_CATEGORY_PLAN_MISMATCH);
        verifyNoInteractions(categories);

        // 만료된 활성 재접수도 이전 작업 ID를 반환할 수 없다.
        var queuedCommand = original.command(key + "-pending");
        long queuedId = register(queuedCommand);
        assertThat(job(queuedId).status()).isEqualTo(JobStatus.QUEUED);
        when(clock.instant()).thenReturn(OLD_EXPIRY);
        clearInvocations(sources, categories);
        assertMigrationError(() -> recheck(originalId, first.evidence(), first.request()), MigrationErrorCode.SOURCE_EXPIRED);
        assertMigrationError(() -> register(queuedCommand), MigrationErrorCode.SOURCE_EXPIRED);
        var expired = job(queuedId);
        assertThat(expired.status()).isEqualTo(JobStatus.QUEUED);
        dispatch(expired);
        assertThat(job(queuedId).status()).isEqualTo(JobStatus.FAILED);
        assertThat(job(queuedId).errorCode()).isEqualTo(MigrationErrorCode.SOURCE_EXPIRED.getCode());
        assertThat(attachmentAttempts(queuedId)).isEmpty();
        verifyNoInteractions(sources, categories);
        assertThat(recheck(replacementId, second.evidence(), second.request())).isEqualTo(second.plan());
        assertThat(files.downloadable(originalId)).isEqualTo(originalFile);
        assertThat(files.downloadable(replacementId)).isEqualTo(replacementFile);
    }

    private ApprovedPlan approved(long id, Pair pair, long basePrice, String skuKey) {
        var job = job(id);
        assertThat(job.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(payload(job)).isEqualTo(pair.payload());
        var evidence = plans.read(id, OWNER, READ);
        byte[] products = pair.product().bytes();
        byte[] skus = pair.sku().bytes();
        var approval = new Approval(planner.sourceRevision(pair.payload(), products, skus), MAPPINGS);
        var previous = planner.assemble(approval, pair.payload(), products, skus, MAPPINGS);
        var planned = new ApprovedPlan(evidence, approval, previous);
        var rechecked = recheck(id, evidence, planned.request());
        assertThat(rechecked).isEqualTo(previous);
        var options = rechecked.products().getFirst().options();
        assertThat(options.basePrice()).isEqualTo(basePrice);
        assertThat(options.skus()).singleElement().satisfies(sku -> assertThat(sku.sourceKey()).isEqualTo(skuKey));
        return planned;
    }

    private SyntheticSource source(Instant issuedAt, long sequence, String csv) {
        UUID id = new UUID((issuedAt.toEpochMilli() << 16) | 0x7000L, Long.MIN_VALUE | sequence);
        var source = new SyntheticSource(id, "\"synthetic-" + sequence + "\"", csv.getBytes(StandardCharsets.UTF_8));
        when(sources.head(OWNER, id)).thenReturn(Optional.of(new Cafe24PreflightSourcePort.Metadata(source.bytes().length, source.tag())));
        when(sources.read(OWNER, id, MAX_BYTES, source.tag())).thenReturn(source.bytes());
        return source;
    }

    private long register(Cafe24PreflightRegisterCommand command) {
        return Long.parseLong(registration.register(command).jobId());
    }

    private List<Integer> attachmentAttempts(long jobId) {
        return jdbc.queryForList("select attempt from operations.job_result_file where job_id = ? order by attempt", Integer.class, jobId);
    }

    private Job job(long id) {
        return jobs.findById(id).orElseThrow();
    }

    private Cafe24PreflightJobPayload payload(Job job) {
        return Cafe24PreflightJobPayload.read(mapper, job.payloadJson());
    }

    private void dispatch(Job job) {
        assertThat(worker.dispatch(job.id(), job.attempt(), TYPE)).isEqualTo(JobDispatchResult.STARTED);
    }

    private Plan recheck(long id, Evidence evidence, PlanRecheck request) {
        return plans.recheckPlan(id, OWNER, READ, evidence, request).plan();
    }

    private static void assertMigrationError(Runnable action, MigrationErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(MigrationException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(code));
    }

    private record SyntheticSource(UUID id, String tag, byte[] bytes) {
        Cafe24PreflightJobPayload.Snapshot snapshot() {
            return new Cafe24PreflightJobPayload.Snapshot(id, (long) bytes.length, tag);
        }
    }

    private record Pair(SyntheticSource product, SyntheticSource sku) {
        Cafe24PreflightRegisterCommand command(String key) {
            return new Cafe24PreflightRegisterCommand(OWNER, key, null, ENCODING,
                new Cafe24PreflightRegisterCommand.Files(product.id().toString(), sku.id().toString()));
        }

        Cafe24PreflightJobPayload payload() {
            return Cafe24PreflightJobPayload.paired(OWNER, ENCODING, product.snapshot(), sku.snapshot());
        }
    }

    private record ApprovedPlan(Evidence evidence, Approval approval, Plan plan) {
        PlanRecheck request() {
            return new PlanRecheck(plan, approval, MAPPINGS);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StorageConfig {
        @Bean
        @Primary
        FakeJobResultStorage syntheticReportStorage(Clock clock) {
            return new FakeJobResultStorage(clock);
        }
    }
}
