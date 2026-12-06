package com.commercefoundry.domainlayer.reorderexplanation.application.service;

import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.REORDER_EXPLANATION;
import static com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationRegistrationCommand.CURRENT_RECIPE_VERSION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.job.adapter.out.persistence.ReorderExplanationJobVisibilityRepositoryAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.entity.JobEntity;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.ReorderExplanationJobVisibilityRepository;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor.RegisteredJobHandler;
import com.commercefoundry.domainlayer.job.application.service.processor.ReorderExplanationJobVisibilityProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationResultResponse.Item;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.presenter.ReorderExplanationResultPresenter;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationExecutionEntity;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.repository.custom.ReorderExplanationResultCustomRepositoryImpl;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationResultQuery;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.in.ReorderExplanationResultInternalUseCase;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationResultProcessor;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=operations", "spring.data.jpa.repositories.enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = ReorderExplanationResultPostgresTest.Config.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@EnabledWithDockerOrOnCi
class ReorderExplanationResultPostgresTest {

    private static final Instant CALCULATED_AT = Instant.parse("2026-11-29T00:00:00.123456Z");
    private static final Instant GENERATED_AT = CALCULATED_AT.plusSeconds(30);
    private static final long OWNER = 70;
    private static final String EXPLANATION = "검증된 설명.";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Configuration(proxyBeanMethods = false)
    @EntityScan(basePackageClasses = {ReorderExplanationExecutionEntity.class, JobEntity.class})
    @EnableJpaRepositories(basePackageClasses = ReorderExplanationJobVisibilityRepository.class,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = ReorderExplanationJobVisibilityRepository.class))
    @Import({QuerydslConfigurer.class, ReorderExplanationResultFacade.class, ReorderExplanationResultProcessor.class, ReorderExplanationResultPresenter.class,
        ReorderExplanationResultCustomRepositoryImpl.class, ReorderExplanationJobVisibilityProcessor.class, ReorderExplanationJobVisibilityRepositoryAdapter.class})
    static class Config {
    }

    @Autowired private ReorderExplanationResultInternalUseCase useCase;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @MockitoBean private JobHandlerProcessor handlers;
    @MockitoSpyBean private ReorderExplanationResultProcessor results;

    @BeforeEach
    void enableResultLookup() {
        given(handlers.find(REORDER_EXPLANATION)).willReturn(Optional.of(mock(RegisteredJobHandler.class)));
    }

    @AfterEach
    void removeFixtures() {
        jdbc.update("delete from operations.reorder_explanation_execution");
        jdbc.update("delete from operations.reorder_explanation_registration");
        jdbc.update("delete from operations.job");
    }

    @Test
    void onlyMatchingSuccessfulResultsForTheRequesterAreReturnedInRequestOrder() {
        for (long skuId = 1; skuId <= 9; skuId++) {
            candidate(skuId, jobId(skuId), jobId(skuId), CALCULATED_AT, CURRENT_RECIPE_VERSION, OWNER, EXPLANATION);
        }
        job(1, "SUCCEEDED", OWNER, REORDER_EXPLANATION, false, "{}");
        job(2, "SUCCEEDED", OWNER, REORDER_EXPLANATION, false, "{}");
        job(3, "SUCCEEDED", OWNER + 1, REORDER_EXPLANATION, false, "{}");
        job(4, "SUCCEEDED", OWNER, "SIZE_CHART_GENERATION", false, "{}");
        job(5, "SUCCEEDED", OWNER, REORDER_EXPLANATION, true, "{}");
        job(6, "CANCELLED", OWNER, REORDER_EXPLANATION, false, "{}");
        job(7, "FAILED", OWNER, REORDER_EXPLANATION, false, "{}");
        job(8, "RUNNING", OWNER, REORDER_EXPLANATION, false, "{}");
        jdbc.update("update operations.job set lease_expires_at = ? where id = ?", Timestamp.from(CALCULATED_AT), jobId(8));
        job(9, "SUCCEEDED", OWNER, REORDER_EXPLANATION, false, null);
        candidate(10, jobId(10), jobId(10), CALCULATED_AT, CURRENT_RECIPE_VERSION, OWNER, EXPLANATION);
        candidate(11, jobId(11), jobId(11), CALCULATED_AT, CURRENT_RECIPE_VERSION, OWNER + 1, EXPLANATION);
        job(11, "SUCCEEDED", OWNER, REORDER_EXPLANATION, false, "{}");

        var response = useCase.find(query(2L, 3L, 6L, 4L, 7L, 8L, 5L, 9L, 10L, 1L, 11L, 12L));

        assertThat(response.calculatedAt()).isEqualTo(CALCULATED_AT.toString());
        assertThat(response.items()).containsExactly(item(2), item(1));
    }

    @Test
    void exactGenerationRecipeJobAndCompletedExecutionAreRequired() {
        candidate(1, jobId(1), jobId(1), CALCULATED_AT.minusNanos(1_000), CURRENT_RECIPE_VERSION, OWNER, EXPLANATION);
        candidate(2, jobId(2), jobId(2), CALCULATED_AT, "older-recipe", OWNER, EXPLANATION);
        candidate(3, jobId(3), jobId(4), CALCULATED_AT, CURRENT_RECIPE_VERSION, OWNER, EXPLANATION);
        candidate(4, jobId(4), jobId(4), CALCULATED_AT, CURRENT_RECIPE_VERSION, OWNER, null);
        candidate(5, jobId(5), jobId(5), CALCULATED_AT, CURRENT_RECIPE_VERSION, OWNER, EXPLANATION);
        jdbc.update("update operations.reorder_explanation_execution set generated_at = ? where sku_id = 5",
            Timestamp.from(CALCULATED_AT.minusNanos(1_000)));
        for (long skuId = 1; skuId <= 5; skuId++) {
            job(skuId, "SUCCEEDED", OWNER, REORDER_EXPLANATION, false, "{}");
        }

        assertThat(useCase.find(query(1L, 2L, 3L, 4L, 5L)).items()).isEmpty();
    }

    @Test
    void bothQueriesUseOneReadOnlyRepeatableReadSnapshot() {
        candidate(1, jobId(1), jobId(1), CALCULATED_AT, CURRENT_RECIPE_VERSION, OWNER, EXPLANATION);
        job(1, "SUCCEEDED", OWNER, REORDER_EXPLANATION, false, "{}");
        var write = new TransactionTemplate(transactions);
        write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(invocation -> {
            var candidates = invocation.callRealMethod();
            assertThat(jdbc.queryForObject("show transaction_isolation", String.class)).isEqualTo("repeatable read");
            assertThat(jdbc.queryForObject("show transaction_read_only", String.class)).isEqualTo("on");
            write.executeWithoutResult(status -> jdbc.update("delete from operations.job where id = ?", jobId(1)));
            return candidates;
        }).when(results).findCandidates(any());

        assertThat(useCase.find(query(1L)).items()).containsExactly(item(1));
        assertThat(useCase.find(query(1L)).items()).isEmpty();
    }

    private void candidate(long skuId, long receiptJobId, long executionJobId, Instant calculatedAt, String recipe, long owner, String explanation) {
        jdbc.update("""
            insert into operations.reorder_explanation_registration (sku_id, calculated_at, recipe_version, job_id, requested_by_member_id)
            values (?, ?, ?, ?, ?)
            """, skuId, Timestamp.from(calculatedAt), recipe, receiptJobId, owner);
        jdbc.update("""
            insert into operations.reorder_explanation_execution (sku_id, calculated_at, recipe_version, job_id, dispatch_token, explanation, generated_at)
            values (?, ?, ?, ?, ?, ?, ?)
            """, skuId, Timestamp.from(calculatedAt), recipe, executionJobId, UUID.randomUUID(), explanation,
            explanation == null ? null : Timestamp.from(GENERATED_AT));
    }

    private void job(long skuId, String status, long owner, String type, boolean cancelled, String result) {
        var time = Timestamp.from(GENERATED_AT);
        jdbc.update("""
            insert into operations.job (id, created_at, updated_at, attempt, cancel_requested, max_attempts, payload_json, priority,
              requested_by_member_id, result_json, scheduled_at, status, type, version)
            values (?, ?, ?, 1, ?, 2, '{}', 0, ?, ?, ?, ?, ?, 0)
            """, jobId(skuId), time, time, cancelled, owner, result, time, status, type);
    }

    private static long jobId(long skuId) {
        return 1_000 + skuId;
    }

    private static Item item(long skuId) {
        return new Item(Long.toString(skuId), EXPLANATION, GENERATED_AT.toString());
    }

    private static ReorderExplanationResultQuery query(Long... skuIds) {
        return new ReorderExplanationResultQuery(List.of(skuIds), CALCULATED_AT, OWNER);
    }
}
