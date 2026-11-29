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
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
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
    @Autowired PlatformTransactionManager transactionManager;

    private SalesDailyReportRepositoryAdapter adapter;
    private TransactionTemplate transactions;

    @BeforeEach
    void setUp() {
        adapter = new SalesDailyReportRepositoryAdapter(summaries, products, paymentMethods, new SnowflakeIdGenerator(1, 1));
        transactions = new TransactionTemplate(transactionManager);
        // deleteAll() 은 isNew() 가 true 인 엔티티를 건너뛴다 — 언제나 새 행으로 보는 엔티티라 bulk 삭제로 비운다
        paymentMethods.deleteAllInBatch();
        products.deleteAllInBatch();
        summaries.deleteAllInBatch();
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
}
