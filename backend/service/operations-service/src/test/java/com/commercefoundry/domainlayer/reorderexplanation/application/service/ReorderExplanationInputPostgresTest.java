package com.commercefoundry.domainlayer.reorderexplanation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.ReorderExplanationInputRepositoryAdapter;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationInputEntity;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Uncertainty;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationInputConflictException;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.in.ReorderExplanationInputUseCase;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationInputProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=operations", "spring.data.jpa.repositories.enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = ReorderExplanationInputPostgresTest.Config.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@EnabledWithDockerOrOnCi
class ReorderExplanationInputPostgresTest {

    private static final Instant CALCULATED_AT = Instant.parse("2026-11-29T00:00:00.123456Z");
    private static final Instant CREATED_AT = CALCULATED_AT.plusSeconds(60);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Configuration(proxyBeanMethods = false)
    @EntityScan(basePackageClasses = ReorderExplanationInputEntity.class)
    @Import({ReorderExplanationInputFacade.class, ReorderExplanationInputProcessor.class, ReorderExplanationInputRepositoryAdapter.class})
    static class Config {

        @Bean
        Clock clock() {
            return Clock.fixed(CREATED_AT, ZoneOffset.UTC);
        }
    }

    @Autowired private ReorderExplanationInputUseCase useCase;
    @Autowired private DataSource dataSource;
    @MockitoSpyBean private ReorderExplanationInputProcessor processor;

    @AfterEach
    void removeFixtures() {
        new JdbcTemplate(dataSource).update("delete from operations.reorder_explanation_input");
    }

    @Test
    void simultaneousInsertsRecoverOnlyTheCommittedFirstInput() throws Exception {
        // 두 요청 모두 이미 비어 있는 키를 읽은 뒤에만 실제 INSERT를 허용한다.
        allowConcurrentInserts();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = executor.submit(() -> useCase.prepare(command(CALCULATED_AT, 101L, "왼쪽 상품명")));
            var right = executor.submit(() -> useCase.prepare(command(CALCULATED_AT, 101L, "오른쪽 상품명")));

            var first = left.get(15, TimeUnit.SECONDS);
            assertThat(right.get(15, TimeUnit.SECONDS)).isEqualTo(first);
            assertThat(first.key().calculatedAt()).isEqualTo(CALCULATED_AT);
            assertThat(first.createdAt()).isEqualTo(CREATED_AT);
            assertThat(first.factsJson()).containsAnyOf("왼쪽 상품명", "오른쪽 상품명");
        }
        assertThat(countInputs()).isOne();
    }

    @Test
    void competingOwnersDoNotReceiveEachOthersInput() throws Exception {
        allowConcurrentInserts();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = executor.submit(() -> prepareOrReject(command(CALCULATED_AT, 101L, "왼쪽 상품명")));
            var right = executor.submit(() -> prepareOrReject(command(CALCULATED_AT, 202L, "오른쪽 상품명")));

            var attempts = List.of(left.get(15, TimeUnit.SECONDS), right.get(15, TimeUnit.SECONDS));
            assertThat(attempts).filteredOn(Optional::isPresent).hasSize(1);
            assertThat(attempts).filteredOn(Optional::isEmpty).hasSize(1);
        }
        assertThat(countInputs()).isOne();
    }

    @Test
    void replayPreservesStoredTextAndOwner() {
        var original = useCase.prepare(command(CALCULATED_AT, 101L, "공개 상품 buyer@example.invalid\n"));
        var renamed = useCase.prepare(command(CALCULATED_AT, 101L, "변경된 상품명"));

        assertThat(renamed).isEqualTo(original);
        assertThat(original.factsJson()).contains("공개 상품 [EMAIL]").doesNotContain("buyer@", "skuId", "requestedByMemberId", "recommendedQuantity");
        assertThatThrownBy(() -> useCase.prepare(command(CALCULATED_AT, 202L, "다른 요청")))
            .isExactlyInstanceOf(ReorderExplanationInputConflictException.class)
            .hasMessage("이미 고정된 재주문 설명 입력입니다.")
            .hasNoCause();
        assertThat(countInputs()).isOne();
    }

    @Test
    void rolledBackInsertLeavesTheKeyAvailable() {
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("저장 후 실패");
        }).doCallRealMethod().when(processor).insert(any());

        assertThatThrownBy(() -> useCase.prepare(command(CALCULATED_AT, 101L, "커밋 전 입력")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("저장 후 실패");
        assertThat(countInputs()).isZero();
        var next = useCase.prepare(command(CALCULATED_AT, 202L, "다시 확보한 입력"));
        assertThat(next.requestedByMemberId()).isEqualTo(202L);
        assertThat(next.factsJson()).contains("다시 확보한 입력");
        assertThat(countInputs()).isOne();
    }

    @Test
    void parallelOldAndNewSnapshotsRetainIndependentFacts() throws Exception {
        Instant refreshedAt = CALCULATED_AT.plusNanos(1_000);
        allowConcurrentInserts();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var oldGeneration = executor.submit(() -> useCase.prepare(command(CALCULATED_AT, 101L, "이전 세대")));
            var newGeneration = executor.submit(() -> useCase.prepare(command(refreshedAt, 202L, "새 세대")));

            var older = oldGeneration.get(15, TimeUnit.SECONDS);
            var newer = newGeneration.get(15, TimeUnit.SECONDS);
            assertThat(older.key().calculatedAt()).isNotEqualTo(newer.key().calculatedAt());
            assertThat(older.factsJson()).contains("이전 세대");
            assertThat(newer.factsJson()).contains("새 세대");
            assertThat(useCase.prepare(command(refreshedAt, 202L, "이름 변경"))).isEqualTo(newer);
        }
        assertThat(countInputs()).isEqualTo(2);
    }

    private Optional<ReorderExplanationInput> prepareOrReject(PrepareReorderExplanationInputCommand input) {
        try {
            return Optional.of(useCase.prepare(input));
        } catch (ReorderExplanationInputConflictException conflict) {
            assertThat(conflict).hasMessage("이미 고정된 재주문 설명 입력입니다.").hasNoCause();
            return Optional.empty();
        }
    }

    private void allowConcurrentInserts() {
        var barrier = new CyclicBarrier(2);
        doAnswer(invocation -> {
            barrier.await(10, TimeUnit.SECONDS);
            return invocation.callRealMethod();
        }).when(processor).insert(any());
    }

    private int countInputs() {
        return new JdbcTemplate(dataSource).queryForObject("select count(*) from operations.reorder_explanation_input", Integer.class);
    }

    private static PrepareReorderExplanationInputCommand command(Instant calculatedAt, long actor, String name) {
        return new PrepareReorderExplanationInputCommand(new ReorderExplanationInput.Key(31L, calculatedAt, "v1"), actor,
            new Facts(name, 28, 20, 19, 10, 8, 4, null, null, List.of(Uncertainty.INCOMING_UNKNOWN)));
    }
}
