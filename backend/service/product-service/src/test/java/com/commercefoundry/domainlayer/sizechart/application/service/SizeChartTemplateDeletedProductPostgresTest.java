package com.commercefoundry.domainlayer.sizechart.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.ProductAdminAuditProcessor;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.ProductRepositoryAdapter;
import com.commercefoundry.domainlayer.product.application.mapper.ProductMapperImpl;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDeleteProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductLookupProcessor;
import com.commercefoundry.domainlayer.sizechart.adapter.in.admin.presenter.SizeChartAdminPresenter;
import com.commercefoundry.domainlayer.sizechart.adapter.out.persistence.ProductSizeChartRepositoryAdapter;
import com.commercefoundry.domainlayer.sizechart.adapter.out.persistence.SizeChartTemplateRepositoryAdapter;
import com.commercefoundry.domainlayer.sizechart.application.command.ProductSizeChartUpsertCommand;
import com.commercefoundry.domainlayer.sizechart.application.command.SizeChartTemplateUpsertCommand;
import com.commercefoundry.domainlayer.sizechart.application.exception.SizeChartErrorCode;
import com.commercefoundry.domainlayer.sizechart.application.exception.SizeChartException;
import com.commercefoundry.domainlayer.sizechart.application.service.processor.ProductSizeChartProcessor;
import com.commercefoundry.domainlayer.sizechart.application.service.processor.SizeChartTemplateProcessor;
import com.commercefoundry.domainlayer.sizechart.domain.model.SizeChartUnit;
import com.commercefoundry.global.config.ProductServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.ProductSizeChartTestPostgres;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 삭제한 상품만 쓰는 템플릿의 삭제 · 수정과 다른 쓰기가 겹치는 경우 (#1909). 어드민 Facade 부터 실제 PostgreSQL 까지 탄다.
 * 겹침은 앞 트랜잭션을 열어 둔 채 뒤 쓰기가 그 PID 를 기다리는 것을 DB 에서 확인한 다음 앞을 커밋한다.
 */
@DataJpaTest
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(ProductSizeChartTestPostgres.RESOURCE_LOCK)
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=product",
    "spring.jpa.properties.hibernate.generate_statistics=true"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({QuerydslConfigurer.class, ProductServiceFeaturesConfig.class, ProductRepositoryAdapter.class, ProductMapperImpl.class,
    ProductLookupProcessor.class, ProductDeleteProcessor.class, ProductSizeChartRepositoryAdapter.class, SizeChartTemplateRepositoryAdapter.class,
    SizeChartTemplateProcessor.class, ProductSizeChartProcessor.class, SizeChartAdminPresenter.class, SizeChartAdminFacade.class,
    SizeChartTemplateDeletedProductPostgresTest.TimeConfig.class})
class SizeChartTemplateDeletedProductPostgresTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = ProductSizeChartTestPostgres.container();

    private static final long ACTOR = 77L;
    private static final long X = 10L;
    private static final long X_COLUMN = 101L;
    private static final long Y = 20L;
    private static final long Y_COLUMN = 201L;
    private static final long LIVE = 1_909_001L;
    private static final long DELETED = 1_909_002L;
    private static final long DELETED_2 = 1_909_003L;

    @Autowired private SizeChartAdminFacade facade;
    @Autowired private ProductDeleteProcessor productDeleteProcessor;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @MockitoBean private ProductAdminAuditProcessor audit;
    @MockitoBean private SnowflakeIdGenerator ids;

    private final AtomicLong sequence = new AtomicLong(100_000);

    @BeforeEach
    void seed() {
        ProductSizeChartTestPostgres.assertNoCommittedFixtures(jdbc);
        when(ids.generateId()).thenAnswer(ignored -> sequence.incrementAndGet());
        insertProduct(LIVE);
        insertProduct(DELETED);
        insertProduct(DELETED_2);
        insertTemplate(X, X_COLUMN);
        insertTemplate(Y, Y_COLUMN);
    }

    @AfterEach
    void clean() {
        ProductSizeChartTestPostgres.cleanCommittedFixtures(jdbc);
        jdbc.update("delete from product.product where id in (?, ?, ?)", LIVE, DELETED, DELETED_2);
    }

    @Test
    @DisplayName("삭제한 상품만 쓰는 템플릿은 남은 칸 · 행 · 표 · 항목과 함께 지워지고, 다른 템플릿의 표는 그대로다")
    void deletesTemplateUsedOnlyByDeletedProducts() {
        saveChart(LIVE, Y, Y_COLUMN);
        saveChart(DELETED, X, X_COLUMN);
        saveChart(DELETED_2, X, X_COLUMN);
        deleteProduct(DELETED);
        deleteProduct(DELETED_2);

        facade.deleteTemplate(X, ACTOR);

        assertThat(jdbc.queryForList("select id from product.size_chart_template", Long.class)).containsExactly(Y);
        assertThat(jdbc.queryForList("select id from product.size_chart_template_column", Long.class)).containsExactly(Y_COLUMN);
        assertThat(jdbc.queryForList("select product_id from product.product_size_chart", Long.class)).containsExactly(LIVE);
        assertThat(count("product_size_row")).isEqualTo(1);
        assertThat(jdbc.queryForList("select column_id from product.product_size_cell", Long.class)).containsExactly(Y_COLUMN);
        assertNoDanglingReferences();
        assertThat(facade.getProductSizeChart(DELETED)).as("삭제한 상품의 어드민 조회").isNull();
        assertThat(facade.getProductSizeChart(LIVE)).isNotNull();
    }

    @Test
    @DisplayName("상품 행이 없는 표는 쓰는 중으로 보지 않는다")
    void chartWithoutProductRowDoesNotBlock() {
        saveChart(DELETED, X, X_COLUMN);
        jdbc.update("delete from product.product where id = ?", DELETED);

        facade.deleteTemplate(X, ACTOR);

        assertThat(count("product_size_chart")).isZero();
        assertNoDanglingReferences();
    }

    @ParameterizedTest(name = "visible={0}, saleStatus={1}")
    @CsvSource({"true, ON_SALE", "false, ON_SALE", "false, STOP_SELLING"})
    @DisplayName("삭제하지 않은 상품이 섞이면 409 · PRODUCT_063 이고 아무것도 지우지 않는다")
    void rejectsDeleteWhenAnyLiveProductUsesTemplate(boolean visible, String saleStatus) {
        saveChart(LIVE, X, X_COLUMN);
        saveChart(DELETED, X, X_COLUMN);
        deleteProduct(DELETED);
        jdbc.update("update product.product set visible = ?, sale_status = ? where id = ?", visible, saleStatus, LIVE);

        rejects(() -> facade.deleteTemplate(X, ACTOR), SizeChartErrorCode.TEMPLATE_IN_USE);

        assertThat(count("size_chart_template")).isEqualTo(2);
        assertThat(count("size_chart_template_column")).isEqualTo(2);
        assertThat(count("product_size_chart")).isEqualTo(2);
        assertThat(count("product_size_row")).isEqualTo(2);
        assertThat(count("product_size_cell")).isEqualTo(2);
    }

    @Test
    @DisplayName("남은 표가 늘어도 삭제가 보내는 문장 수는 같다")
    void deleteStatementCountDoesNotGrowWithCharts() {
        saveChart(DELETED, X, X_COLUMN);
        deleteProduct(DELETED);
        long one = statementsOf(() -> facade.deleteTemplate(X, ACTOR));

        insertTemplate(X, X_COLUMN);
        saveChart(DELETED, X, X_COLUMN);
        saveChart(DELETED_2, X, X_COLUMN);
        deleteProduct(DELETED_2);
        long two = statementsOf(() -> facade.deleteTemplate(X, ACTOR));

        assertThat(two).isEqualTo(one);
    }

    @Test
    @DisplayName("수정: 표가 하나도 없으면 항목을 새 아이디로 바꾼다")
    void updateWithoutChartsReplacesColumns() {
        facade.updateTemplate(X, template("새 이름", SizeChartUnit.CM, column(X_COLUMN, "가슴둘레", 0)), ACTOR);

        assertThat(columnIds(X)).hasSize(1).doesNotContain(X_COLUMN);
    }

    @Test
    @DisplayName("수정: 삭제한 상품의 표만 있고 구조가 같으면 항목 아이디와 표를 유지한다")
    void updateKeepsChartsOfDeletedProductsWhenStructureIsSame() {
        saveChart(DELETED, X, X_COLUMN);
        deleteProduct(DELETED);

        facade.updateTemplate(X, template("새 이름", SizeChartUnit.CM, column(X_COLUMN, "가슴둘레", 0)), ACTOR);

        assertThat(columnIds(X)).containsExactly(X_COLUMN);
        assertThat(facade.getProductSizeChart(DELETED).templateName()).isEqualTo("새 이름");
        assertThat(count("product_size_cell")).isEqualTo(1);
        assertNoDanglingReferences();
    }

    @Test
    @DisplayName("수정: 삭제한 상품의 표만 있고 구조가 바뀌면 남은 표를 지우고 항목을 바꾼다. 다른 템플릿의 표는 그대로다")
    void updateRemovesChartsOfDeletedProductsWhenStructureChanges() {
        saveChart(LIVE, Y, Y_COLUMN);
        saveChart(DELETED, X, X_COLUMN);
        deleteProduct(DELETED);

        facade.updateTemplate(X, template("인치", SizeChartUnit.INCH, column(X_COLUMN, "가슴", 0), column(null, "소매", 1)), ACTOR);

        assertThat(columnIds(X)).hasSize(2).doesNotContain(X_COLUMN);
        assertThat(jdbc.queryForObject("select base_unit from product.size_chart_template where id = ?", String.class, X)).isEqualTo("INCH");
        assertThat(jdbc.queryForList("select product_id from product.product_size_chart", Long.class)).containsExactly(LIVE);
        assertThat(count("product_size_cell")).isEqualTo(1);
        assertNoDanglingReferences();
    }

    @Test
    @DisplayName("수정: 삭제하지 않은 상품이 섞이면 구조 변경은 PRODUCT_062 이고 표는 그대로다")
    void updateKeepsStructureLockWhenAnyLiveProductUsesTemplate() {
        saveChart(LIVE, X, X_COLUMN);
        saveChart(DELETED, X, X_COLUMN);
        deleteProduct(DELETED);

        rejects(() -> facade.updateTemplate(X, template("인치", SizeChartUnit.INCH, column(X_COLUMN, "가슴", 0)), ACTOR),
            SizeChartErrorCode.TEMPLATE_STRUCTURE_LOCKED);

        assertThat(count("product_size_chart")).isEqualTo(2);
        assertThat(columnIds(X)).containsExactly(X_COLUMN);
    }

    @Test
    @DisplayName("겹침: 템플릿 삭제가 먼저면 판매 중 상품의 저장은 기다렸다가 400 · PRODUCT_065 다")
    void saveAfterTemplateDeleteIsRejected() throws Exception {
        saveChart(DELETED, X, X_COLUMN);
        deleteProduct(DELETED);

        Throwable failure = overlap(() -> facade.deleteTemplate(X, ACTOR), () -> saveChart(LIVE, X, X_COLUMN));

        assertError(failure, SizeChartErrorCode.TEMPLATE_REFERENCE_NOT_FOUND);
        assertThat(count("product_size_chart")).isZero();
        assertNoDanglingReferences();
    }

    @Test
    @DisplayName("겹침: 판매 중 상품의 저장이 먼저면 템플릿 삭제는 기다렸다가 409 · PRODUCT_063 이고 표가 모두 남는다")
    void templateDeleteAfterSaveIsRejected() throws Exception {
        saveChart(DELETED, X, X_COLUMN);
        deleteProduct(DELETED);

        Throwable failure = overlap(() -> saveChart(LIVE, X, X_COLUMN), () -> facade.deleteTemplate(X, ACTOR));

        assertError(failure, SizeChartErrorCode.TEMPLATE_IN_USE);
        assertThat(count("product_size_chart")).isEqualTo(2);
        assertThat(count("product_size_cell")).isEqualTo(2);
        assertNoDanglingReferences();
    }

    @Test
    @DisplayName("겹침: 삭제한 상품의 표를 Y 로 옮기는 저장이 먼저면 X 는 지워지고 옮긴 표와 칸은 온전하다")
    void templateDeleteLeavesChartMovedToAnotherTemplate() throws Exception {
        saveChart(DELETED, X, X_COLUMN);
        saveChart(DELETED_2, X, X_COLUMN);
        deleteProduct(DELETED);
        deleteProduct(DELETED_2);

        Throwable failure = overlap(() -> saveChart(DELETED, Y, Y_COLUMN), () -> facade.deleteTemplate(X, ACTOR));

        assertThat(failure).isNull();
        assertOnlyChartOfDeletedProductOnY();
    }

    @Test
    @DisplayName("겹침: 옮기는 저장이 표 행만 잠근 때에도 템플릿 삭제는 칸을 건드리기 전에 기다려 서로 막지 않는다")
    void templateDeleteWaitsForChartBeforeTouchingChildren() throws Exception {
        saveChart(DELETED, X, X_COLUMN);
        deleteProduct(DELETED);

        Throwable failure = overlap(
            () -> jdbc.queryForList("select id from product.product_size_chart where product_id = ? for update", DELETED),
            () -> saveChart(DELETED, Y, Y_COLUMN),
            () -> facade.deleteTemplate(X, ACTOR)
        );

        assertThat(failure).isNull();
        assertOnlyChartOfDeletedProductOnY();
    }

    @Test
    @DisplayName("겹침: X 삭제가 먼저면 표를 Y 로 옮기는 저장은 지워진 표 대신 새 표를 만든다")
    void moveToAnotherTemplateAfterTemplateDeleteCreatesNewChart() throws Exception {
        saveChart(DELETED, X, X_COLUMN);
        deleteProduct(DELETED);

        Throwable failure = overlap(() -> facade.deleteTemplate(X, ACTOR), () -> saveChart(DELETED, Y, Y_COLUMN));

        assertThat(failure).isNull();
        assertOnlyChartOfDeletedProductOnY();
    }

    @Test
    @DisplayName("겹침: 상품 삭제가 커밋되기 전이면 템플릿 삭제는 409, 커밋된 뒤면 성공한다")
    void templateDeleteSeesOnlyCommittedProductDelete() throws Exception {
        saveChart(DELETED, X, X_COLUMN);
        CountDownLatch deletedButOpen = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            try {
                Future<?> productDelete = executor.submit(() -> transaction().executeWithoutResult(ignored -> {
                    productDeleteProcessor.delete(DELETED);
                    assertThat(isDeletedInCurrentTransaction(DELETED)).isTrue();
                    deletedButOpen.countDown();
                    await(release);
                }));
                await(deletedButOpen);
                rejects(() -> facade.deleteTemplate(X, ACTOR), SizeChartErrorCode.TEMPLATE_IN_USE);
                assertThat(count("product_size_chart")).isEqualTo(1);
                release.countDown();
                productDelete.get(10, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }

        facade.deleteTemplate(X, ACTOR);

        assertThat(count("product_size_chart")).isZero();
        assertNoDanglingReferences();
    }

    private Throwable overlap(Runnable first, Runnable second) throws Exception {
        return overlap(first, () -> { }, second);
    }

    /**
     * first 를 커밋하지 않은 채 second 가 first 의 잠금을 기다리는 것을 확인한 뒤, 같은 트랜잭션에서 rest 를 마저 하고 커밋한다.
     * second 가 던진 예외(없으면 null)를 돌려준다.
     */
    private Throwable overlap(Runnable first, Runnable rest, Runnable second) throws Exception {
        CountDownLatch firstWritten = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger firstPid = new AtomicInteger();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            try {
                Future<?> holder = executor.submit(() -> transaction().executeWithoutResult(ignored -> {
                    first.run();
                    firstPid.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                    firstWritten.countDown();
                    await(release);
                    rest.run();
                }));
                await(firstWritten);
                Future<?> waiter = executor.submit(second);
                awaitBlockedBy(firstPid.get(), waiter);
                release.countDown();
                holder.get(10, TimeUnit.SECONDS);
                try {
                    waiter.get(10, TimeUnit.SECONDS);
                    return null;
                } catch (ExecutionException exception) {
                    return exception.getCause();
                }
            } finally {
                release.countDown();
            }
        }
    }

    /** 잠금 대기 상한(2초) 안에 확인한다. 고정 시간을 기다리지 않고 DB 가 대기를 보고할 때까지 되묻는다. */
    private void awaitBlockedBy(int holderPid, Future<?> waiter) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_800);
        while (System.nanoTime() < deadline) {
            Boolean blocked = jdbc.queryForObject("""
                select exists (select 1 from pg_stat_activity
                 where wait_event_type = 'Lock' and ? = any (pg_blocking_pids(pid)))
                """, Boolean.class, holderPid);
            if (Boolean.TRUE.equals(blocked)) {
                return;
            }
            assertThat(waiter.isDone()).as("뒤 쓰기가 앞 트랜잭션을 기다리지 않고 끝났다").isFalse();
            Thread.onSpinWait();
        }
        throw new AssertionError("PID " + holderPid + " 를 기다리는 쓰기가 없다");
    }

    private void assertOnlyChartOfDeletedProductOnY() {
        assertThat(jdbc.queryForList("select id from product.size_chart_template", Long.class)).containsExactly(Y);
        assertThat(jdbc.queryForList("select product_id, template_id from product.product_size_chart"))
            .containsExactly(Map.of("product_id", DELETED, "template_id", Y));
        assertThat(count("product_size_row")).isEqualTo(1);
        assertThat(jdbc.queryForList("select column_id from product.product_size_cell", Long.class)).containsExactly(Y_COLUMN);
        assertNoDanglingReferences();
        assertThat(facade.getProductSizeChart(DELETED).rows()).hasSize(1);
    }

    /** 표 → 템플릿, 행 → 표, 칸 → 행, 칸 → 항목, 항목 → 템플릿 참조가 모두 있는 행을 가리킨다. */
    private void assertNoDanglingReferences() {
        Long dangling = jdbc.queryForObject("""
            select (select count(*) from product.product_size_chart c
                     where not exists (select 1 from product.size_chart_template t where t.id = c.template_id))
                 + (select count(*) from product.product_size_row r
                     where not exists (select 1 from product.product_size_chart c where c.id = r.size_chart_id))
                 + (select count(*) from product.product_size_cell x
                     where not exists (select 1 from product.product_size_row r where r.id = x.row_id))
                 + (select count(*) from product.product_size_cell x
                     where not exists (select 1 from product.size_chart_template_column k where k.id = x.column_id))
                 + (select count(*) from product.size_chart_template_column k
                     where not exists (select 1 from product.size_chart_template t where t.id = k.template_id))
            """, Long.class);
        assertThat(dangling).as("끊긴 참조").isZero();
    }

    private static void rejects(ThrowingCallable work, SizeChartErrorCode code) {
        assertThatThrownBy(work).satisfies(failure -> assertError(failure, code));
    }

    private static void assertError(Throwable failure, SizeChartErrorCode code) {
        assertThat(failure).isInstanceOfSatisfying(SizeChartException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    private void saveChart(long productId, long templateId, long columnId) {
        facade.replaceProductSizeChart(productId, new ProductSizeChartUpsertCommand(templateId, null, List.of(
            new ProductSizeChartUpsertCommand.Row("S", 0, List.of(new ProductSizeChartUpsertCommand.Cell(columnId, new BigDecimal("50.0"))))
        )), ACTOR);
    }

    private void deleteProduct(long productId) {
        transaction().executeWithoutResult(ignored -> productDeleteProcessor.delete(productId));
    }

    private boolean isDeletedInCurrentTransaction(long productId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select deleted_at is not null from product.product where id = ?", Boolean.class, productId));
    }

    private long statementsOf(Runnable work) {
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        work.run();
        return statistics.getPrepareStatementCount();
    }

    private long count(String table) {
        return jdbc.queryForObject("select count(*) from product." + table, Long.class);
    }

    private List<Long> columnIds(long templateId) {
        return jdbc.queryForList("select id from product.size_chart_template_column where template_id = ?", Long.class, templateId);
    }

    private void insertProduct(long id) {
        jdbc.update("""
            insert into product.product (id, created_at, updated_at, category_id, custom_order, name, preorder,
                sale_price_amount, sale_price_currency, sale_status, version, visible)
            values (?, now(), now(), 1, false, 'P', false, 1000, 'KRW', 'ON_SALE', 0, true)
            """, id);
    }

    private void insertTemplate(long id, long columnId) {
        jdbc.update("insert into product.size_chart_template (id, created_at, updated_at, name, base_unit, revision) values (?, now(), now(), ?, 'CM', 0)",
            id, "템플릿 " + id);
        jdbc.update("""
            insert into product.size_chart_template_column (id, created_at, updated_at, template_id, name, display_order)
            values (?, now(), now(), ?, '가슴', 0)
            """, columnId, id);
    }

    private static SizeChartTemplateUpsertCommand template(String name, SizeChartUnit unit, SizeChartTemplateUpsertCommand.Column... columns) {
        return new SizeChartTemplateUpsertCommand(name, unit, List.of(columns));
    }

    private static SizeChartTemplateUpsertCommand.Column column(Long columnId, String name, int displayOrder) {
        return new SizeChartTemplateUpsertCommand.Column(columnId, name, null, displayOrder);
    }

    private TransactionTemplate transaction() {
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        transaction.setTimeout(20);
        return transaction;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).as("쓰기 순서 맞춤").isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    @TestConfiguration
    static class TimeConfig {
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }
}
