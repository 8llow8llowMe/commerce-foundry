package com.commercefoundry.domainlayer.salesreport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.SalesDailyReportRepositoryAdapter;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailyPaymentMethodEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailyProductEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailySummaryEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailyPaymentMethodRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailyProductRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailySummaryRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.SalesReportRepositoryAdapter;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesReportRepository;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesReportSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 일별 매출 요약 저장 — 스냅숏 DDL 을 적용한 H2 에 {@code validate} 로 엔티티를 대조하고, 날짜 교체가 그 날짜만 지우고 다시 넣는지 · uk 를 본다.
 * 기존 operations 영속 슬라이스(StoreFooterH2Test)와 같은 구성이다. 쓰기 Processor 의 트랜잭션은 {@link TransactionTemplate} 이 대신한다.
 */
@DataJpaTest
@EntityScan(basePackageClasses = SalesDailySummaryEntity.class)
@EnableJpaRepositories(basePackageClasses = SalesDailySummaryRepository.class)
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:sales-daily-report-220;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.jpa.hibernate.ddl-auto=validate", "spring.sql.init.mode=always",
    "spring.sql.init.schema-locations=classpath:ddl/operations-schema.sql", "spring.jpa.defer-datasource-initialization=false"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SalesDailyReportH2Test {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 28);
    private static final LocalDate OTHER_DAY = LocalDate.of(2026, 11, 27);
    private static final Instant FIRST_RUN = Instant.parse("2026-11-29T21:00:00Z");
    private static final Instant SECOND_RUN = Instant.parse("2026-11-30T21:00:00Z");

    @Autowired SalesDailySummaryRepository summaries;
    @Autowired SalesDailyProductRepository products;
    @Autowired SalesDailyPaymentMethodRepository paymentMethods;
    @Autowired SalesReportRepository reports;
    @Autowired PlatformTransactionManager transactionManager;

    private SalesDailyReportRepositoryAdapter adapter;
    private SalesReportRepositoryAdapter reportAdapter;
    private TransactionTemplate transactions;

    @BeforeEach
    void setUp() {
        adapter = new SalesDailyReportRepositoryAdapter(summaries, products, paymentMethods, new SnowflakeIdGenerator(1, 1));
        reportAdapter = new SalesReportRepositoryAdapter(reports, summaries, products, paymentMethods);
        transactions = new TransactionTemplate(transactionManager);
        // deleteAll() 은 isNew() 가 true 인 엔티티를 건너뛴다 — 언제나 새 행으로 보는 엔티티라 bulk 삭제로 비운다
        paymentMethods.deleteAllInBatch();
        products.deleteAllInBatch();
        summaries.deleteAllInBatch();
        reports.deleteAllInBatch();
    }

    private static SalesDailyReport report(LocalDate salesDate, Instant aggregatedAt, long grossAmount, boolean withInternational) {
        List<SalesDailyReport.Summary> summaryRows = withInternational
            ? List.of(new SalesDailyReport.Summary("KRW", "DOMESTIC", 2, grossAmount - 3000, 3000, grossAmount, 0, grossAmount, 0, 0),
                new SalesDailyReport.Summary("USD", "INTERNATIONAL", 1, 4000, 1500, 5500, 5500, 0, 1, 0))
            : List.of(new SalesDailyReport.Summary("KRW", "DOMESTIC", 2, grossAmount - 3000, 3000, grossAmount, 0, grossAmount, 0, 0));
        List<SalesDailyReport.Product> productRows = List.of(
            new SalesDailyReport.Product(7301, "KRW", "저고리", 2, 50000, 2, 1011L, "저고리", 1001L, "상의"),
            new SalesDailyReport.Product(7302, "KRW", "치마", 1, 30000, 1, null, null, null, null));
        List<SalesDailyReport.PaymentMethod> methodRows = List.of(new SalesDailyReport.PaymentMethod("KRW", "CARD", 2, grossAmount));
        return new SalesDailyReport(salesDate, "v1", withInternational, aggregatedAt, summaryRows, productRows, methodRows);
    }

    private void replace(SalesDailyReport report) {
        transactions.executeWithoutResult(status -> adapter.replace(report));
    }

    @Test
    void replacingADateDeletesOnlyThatDateAndInsertsTheNewRows() {
        replace(report(DAY, FIRST_RUN, 83000, true));
        replace(report(OTHER_DAY, FIRST_RUN, 20000, false));

        replace(report(DAY, SECOND_RUN, 90000, false));

        assertThat(summaries.findAllBySalesDate(DAY)).singleElement().satisfies(row -> {
            assertThat(row.getGrossAmount()).isEqualTo(90000);
            assertThat(row.getCurrency()).isEqualTo("KRW");
            assertThat(row.getDefinitionVersion()).isEqualTo("v1");
            assertThat(row.getAggregatedAt()).isEqualTo(SECOND_RUN);
        });
        assertThat(products.findAllBySalesDate(DAY)).hasSize(2).allSatisfy(row -> {
            assertThat(row.isProductsTruncated()).isFalse();
            assertThat(row.getAggregatedAt()).isEqualTo(SECOND_RUN);
        });
        assertThat(products.findAllBySalesDate(DAY)).filteredOn(row -> row.getProductId() == 7302).singleElement().satisfies(row -> {
            assertThat(row.getCategoryId()).isNull();
            assertThat(row.getRootCategoryName()).isNull();
        });
        assertThat(paymentMethods.findAllBySalesDate(DAY)).singleElement()
            .satisfies(row -> assertThat(row.getGrossApprovedAmount()).isEqualTo(90000));

        assertThat(summaries.findAllBySalesDate(OTHER_DAY)).singleElement().satisfies(row -> {
            assertThat(row.getGrossAmount()).isEqualTo(20000);
            assertThat(row.getAggregatedAt()).isEqualTo(FIRST_RUN);
        });
        assertThat(products.findAllBySalesDate(OTHER_DAY)).hasSize(2);
        assertThat(paymentMethods.findAllBySalesDate(OTHER_DAY)).hasSize(1);
        assertThat(summaries.count()).isEqualTo(2);
    }

    @Test
    void replacingTheSameReportTwiceIsIdempotent() {
        SalesDailyReport same = report(DAY, FIRST_RUN, 83000, true);

        replace(same);
        replace(same);

        assertThat(summaries.findAllBySalesDate(DAY)).hasSize(2);
        assertThat(products.findAllBySalesDate(DAY)).hasSize(2);
        assertThat(paymentMethods.findAllBySalesDate(DAY)).hasSize(1);
    }

    @Test
    void uniqueKeysRejectDuplicateRowsOfADate() {
        SalesDailyReport day = report(DAY, FIRST_RUN, 83000, false);

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> summaries.saveAllAndFlush(List.of(
            SalesDailySummaryEntity.of(1L, day, day.summaries().get(0)), SalesDailySummaryEntity.of(2L, day, day.summaries().get(0))))))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> products.saveAllAndFlush(List.of(
            SalesDailyProductEntity.of(3L, day, day.products().get(0)), SalesDailyProductEntity.of(4L, day, day.products().get(0))))))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> paymentMethods.saveAllAndFlush(List.of(
            SalesDailyPaymentMethodEntity.of(5L, day, day.paymentMethods().get(0)), SalesDailyPaymentMethodEntity.of(6L, day, day.paymentMethods().get(0))))))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(summaries.count()).isZero();
        assertThat(products.count()).isZero();
        assertThat(paymentMethods.count()).isZero();
    }

    @Test
    void reportReadsDailyRowsOfARangeWithProductTotalsGroupedInTheDatabase() {
        replace(report(DAY, FIRST_RUN, 83000, true));
        replace(report(OTHER_DAY, FIRST_RUN, 20000, false));

        SalesDailyRowsQueryResult both = transactions.execute(status -> reportAdapter.readDailyRows(OTHER_DAY, DAY));

        assertThat(both.summaries()).hasSize(3);
        assertThat(both.summaries()).filteredOn(row -> row.currency().equals("USD")).singleElement().satisfies(row -> {
            assertThat(row.salesDate()).isEqualTo(DAY);
            assertThat(row.shippingScope()).isEqualTo("INTERNATIONAL");
            assertThat(row.refundedAmount()).isEqualTo(5500);
            assertThat(row.definitionVersion()).isEqualTo("v1");
        });
        assertThat(both.productTotals()).hasSize(2);
        assertThat(both.productTotals()).filteredOn(row -> row.productId() == 7301).singleElement().satisfies(row -> {
            assertThat(row.quantity()).isEqualTo(4);
            assertThat(row.lineAmount()).isEqualTo(100000);
            assertThat(row.orderCount()).isEqualTo(4);
            assertThat(row.rootCategoryId()).isEqualTo(1001L);
            assertThat(row.rootCategoryName()).isEqualTo("상의");
            assertThat(row.lastSalesDate()).isEqualTo(DAY);
        });
        assertThat(both.productTotals()).filteredOn(row -> row.productId() == 7302).singleElement()
            .satisfies(row -> assertThat(row.rootCategoryId()).isNull());
        assertThat(both.paymentMethods()).hasSize(2);
        assertThat(both.truncatedDates()).containsExactly(DAY);

        SalesDailyRowsQueryResult oneDay = transactions.execute(status -> reportAdapter.readDailyRows(OTHER_DAY, OTHER_DAY));
        assertThat(oneDay.productTotals()).filteredOn(row -> row.productId() == 7301).singleElement()
            .satisfies(row -> assertThat(row.quantity()).isEqualTo(2));
        assertThat(oneDay.truncatedDates()).isEmpty();
        assertThat(reportAdapter.findDailySummaries(OTHER_DAY, OTHER_DAY)).singleElement()
            .satisfies(row -> assertThat(row.grossAmount()).isEqualTo(20000));
        assertThat(reportAdapter.findDailySummaries(DAY.plusDays(1), DAY.plusDays(7))).isEmpty();
    }

    private static SalesReport salesReport(long id, SalesReportPeriod.Type periodType, LocalDate day, SalesReport.Source source, Long jobId) {
        return new SalesReport(id, SalesReportPeriod.containing(periodType, day), source, jobId, "v1", "{\"currencies\":[],\"notices\":[\"카테고리는 지금 기준입니다.\"]}",
            Instant.parse("2026-11-29T22:00:00Z").plusSeconds(id));
    }

    @Test
    void salesReportsAreStoredAsHistoryAndListedNewestFirstWithoutTheResult() {
        SalesReport first = salesReport(101L, SalesReportPeriod.Type.DAILY, DAY, SalesReport.Source.SCHEDULED, 9001L);
        transactions.executeWithoutResult(status -> {
            reportAdapter.insert(first);
            reportAdapter.insert(salesReport(102L, SalesReportPeriod.Type.WEEKLY, DAY, SalesReport.Source.SCHEDULED, 9002L));
            reportAdapter.insert(salesReport(103L, SalesReportPeriod.Type.DAILY, DAY, SalesReport.Source.REQUESTED, null));
        });

        Page<SalesReportSummaryQueryResult> all = transactions.execute(status -> reportAdapter.findSummaryPage(null, 0, 2));
        assertThat(all.getTotalElements()).isEqualTo(3);
        assertThat(all.getContent()).extracting(SalesReportSummaryQueryResult::reportId).containsExactly(103L, 102L);
        assertThat(all.getContent().get(0).jobId()).isNull();
        assertThat(all.getContent().get(0).source()).isEqualTo(SalesReport.Source.REQUESTED);

        Page<SalesReportSummaryQueryResult> daily = transactions.execute(status -> reportAdapter.findSummaryPage(SalesReportPeriod.Type.DAILY, 0, 10));
        assertThat(daily.getTotalElements()).isEqualTo(2);
        assertThat(daily.getContent()).extracting(SalesReportSummaryQueryResult::reportId).containsExactly(103L, 101L);
        assertThat(daily.getContent().get(1).startDate()).isEqualTo(DAY);
        assertThat(daily.getContent().get(1).endDate()).isEqualTo(DAY);

        assertThat(reportAdapter.existsByIdAndJobId(101L, 9001L)).isTrue();
        assertThat(reportAdapter.existsByIdAndJobId(102L, 9001L)).isFalse();
        assertThat(reportAdapter.existsByIdAndJobId(103L, 9001L)).isFalse();
        assertThat(reportAdapter.existsByIdAndJobId(999L, 9001L)).isFalse();

        SalesReport found = transactions.execute(status -> reportAdapter.findById(101L).orElseThrow());
        assertThat(found).isEqualTo(first);
        Optional<SalesReport> missing = transactions.execute(status -> reportAdapter.findById(999L));
        assertThat(missing).isEmpty();
        SalesReport weekly = transactions.execute(status -> reportAdapter.findById(102L).orElseThrow());
        assertThat(weekly.period()).isEqualTo(new SalesReportPeriod(SalesReportPeriod.Type.WEEKLY, LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 29)));
    }
}
