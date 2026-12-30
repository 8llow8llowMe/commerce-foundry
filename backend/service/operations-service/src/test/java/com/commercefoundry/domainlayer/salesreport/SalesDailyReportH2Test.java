package com.commercefoundry.domainlayer.salesreport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.SalesReportSourceClientAdapter;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.OrderSalesSummaryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.PaymentApprovalSummaryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.ProductCategoryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse.Group;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse.Money;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse.Product;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.PaymentApprovalSummaryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.ProductCategoryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.support.SalesReportSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.SalesDailyReportRepositoryAdapter;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailyPaymentMethodEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailyProductEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailySummaryEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailyPaymentMethodRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailyProductRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailySummaryRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.SalesReportRepositoryAdapter;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesReportRepository;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportContent;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportRemoteFailure;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportSourcePort;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.OrderSalesSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.PaymentApprovalSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.ProductCategoryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesReportSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesDailyAggregateJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesDailyReportWriteProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.CategoryTotal;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.CurrencyTotal;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.ProductTotal;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 일별 매출 요약 저장 — 스냅숏 DDL 을 적용한 H2 에 {@code validate} 로 엔티티를 대조하고, 날짜 교체가 그 날짜만 지우고 다시 넣는지 · uk 를 본다.
 * 저장소 직접 검증은 TransactionTemplate 을 쓰고, 작업 재시도는 실제 쓰기·조회 Processor 의 트랜잭션으로 검증한다.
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
@Import({SalesDailyReportRepositoryAdapter.class, SalesReportRepositoryAdapter.class, SalesDailyReportWriteProcessor.class,
    SalesReportStoreProcessor.class, SalesDailyReportH2Test.TestBeans.class})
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

    @Autowired SalesDailyReportRepositoryAdapter adapter;
    @Autowired SalesReportRepositoryAdapter reportAdapter;
    @Autowired SalesDailyReportWriteProcessor writer;
    @Autowired SalesReportStoreProcessor reportStore;
    @Autowired SnowflakeIdGenerator ids;
    @Autowired JsonMapper json;
    private TransactionTemplate transactions;

    @BeforeEach
    void setUp() {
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

    @Test
    void rangeTotalsMatchTheReportCalculationAndKeepMissingAndTruncatedDates() {
        ZoneId zone = ZoneId.of("Asia/Seoul");
        LocalDate firstDay = LocalDate.of(2026, 10, 1);
        LocalDate lastDay = LocalDate.of(2026, 10, 31);
        replace(report(firstDay, FIRST_RUN, 83000, true));
        replace(report(lastDay, FIRST_RUN, 20000, false));
        replace(report(lastDay.plusDays(1), FIRST_RUN, 990000, false));

        var month = reportStore.readRangeTotals(firstDay, lastDay, zone);

        var rows = reportStore.readGenerationRows(SalesReportPeriod.containing(SalesReportPeriod.Type.MONTHLY, firstDay));
        var report = SalesReportContent.assemble(SalesReportPeriod.containing(SalesReportPeriod.Type.MONTHLY, firstDay), zone,
            rows.current(), rows.previousSummaries(), false);
        assertThat(month.currencies()).extracting(row -> row.currency().name(), CurrencyTotal::netAmount, CurrencyTotal::orderCount)
            .containsExactlyElementsOf(report.currencies().stream()
                .map(section -> tuple(section.currency(), section.totals().netAmount(), section.totals().orderCount())).toList())
            .containsExactly(tuple("KRW", 103000L, 4L), tuple("USD", 0L, 1L));
        var krw = month.currencies().getFirst();
        assertThat(krw.topProducts()).containsExactly(new ProductTotal("저고리", 4, 100000), new ProductTotal("치마", 2, 60000));
        assertThat(krw.categories()).containsExactlyInAnyOrder(new CategoryTotal("상의", true, 4, 100000), new CategoryTotal("", false, 2, 60000));
        assertThat(month.missingDates()).hasSize(29).startsWith(firstDay.plusDays(1)).endsWith(lastDay.minusDays(1));
        assertThat(month.truncatedDates()).containsExactly(firstDay);

        // 달을 걸치는 임의 범위도 받는다. 행이 하나도 없으면 통화 없이 모든 날짜가 비어 있다
        var acrossMonths = reportStore.readRangeTotals(lastDay, lastDay.plusDays(1), zone);
        assertThat(acrossMonths.currencies()).singleElement().satisfies(row -> assertThat(row.netAmount()).isEqualTo(1010000));
        assertThat(acrossMonths.missingDates()).isEmpty();
        var empty = reportStore.readRangeTotals(DAY, DAY, zone);
        assertThat(empty.currencies()).isEmpty();
        assertThat(empty.missingDates()).containsExactly(DAY);
        assertThat(reports.count()).as("리포트를 저장하지 않는다").isZero();
    }

    @Test
    void monthlyReportSumsApprovalsByCurrencyAndMethodAcrossTheInclusivePeriod() {
        LocalDate firstDay = LocalDate.of(2026, 10, 1);
        LocalDate lastDay = LocalDate.of(2026, 10, 31);
        writer.replace(new SalesDailyReport(firstDay, "v1", false, FIRST_RUN, List.of(
            new SalesDailyReport.Summary("KRW", "DOMESTIC", 3, 100_000, 0, 100_000, 20_000, 80_000, 1, 0),
            new SalesDailyReport.Summary("USD", "INTERNATIONAL", 2, 4_400, 0, 4_400, 300, 4_100, 0, 1)), List.of(), List.of(
            new SalesDailyReport.PaymentMethod("KRW", "CARD", 2, 70_000),
            new SalesDailyReport.PaymentMethod("KRW", "EASY_PAY", 1, 35_000),
            new SalesDailyReport.PaymentMethod("USD", "CARD", 3, 6_500))));
        writer.replace(new SalesDailyReport(lastDay, "v1", false, FIRST_RUN, List.of(
            new SalesDailyReport.Summary("KRW", "DOMESTIC", 3, 60_000, 0, 60_000, 10_000, 50_000, 0, 1),
            new SalesDailyReport.Summary("USD", "INTERNATIONAL", 1, 1_600, 0, 1_600, 0, 1_600, 0, 0)), List.of(), List.of(
            new SalesDailyReport.PaymentMethod("KRW", "CARD", 1, 40_000),
            new SalesDailyReport.PaymentMethod("KRW", "EASY_PAY", 2, 25_000),
            new SalesDailyReport.PaymentMethod("USD", "CARD", 1, 2_500))));
        var outsideMonth = List.of(new SalesDailyReport.PaymentMethod("KRW", "CARD", 7, 420_000));
        writer.replace(new SalesDailyReport(firstDay.minusDays(1), "v1", false, FIRST_RUN, List.of(), List.of(), outsideMonth));
        writer.replace(new SalesDailyReport(lastDay.plusDays(1), "v1", false, FIRST_RUN, List.of(), List.of(), outsideMonth));

        var properties = new SalesReportProperties(true, ZoneId.of("Asia/Seoul"), 2, false);
        var reportJob = new SalesReportJobProcessor(properties, reportStore, ids, json, Clock.fixed(FIRST_RUN, ZoneOffset.UTC));
        var outcome = reportJob.execute(attempt(22004L, "{\"period\":\"MONTHLY\",\"date\":\"2026-10-15\",\"source\":\"REQUESTED\"}", 1, FIRST_RUN));
        long reportId = Long.parseLong(json.readTree(outcome.resultJson()).path("reportId").asString());
        var saved = reportStore.get(reportId);

        assertThat(saved.periodType()).isEqualTo(SalesReportPeriod.Type.MONTHLY);
        assertThat(saved.startDate()).isEqualTo(firstDay);
        assertThat(saved.endDate()).isEqualTo(lastDay);
        var currencies = saved.result().path("currencies");
        assertThat(currencies).hasSize(2);
        var krw = currencies.get(0);
        assertThat(krw.path("currency").asString()).isEqualTo("KRW");
        assertThat(krw.path("totals").path("grossAmount").asLong()).isEqualTo(160_000);
        assertThat(krw.path("totals").path("refundedAmount").asLong()).isEqualTo(30_000);
        assertThat(krw.path("totals").path("netAmount").asLong()).isEqualTo(130_000);
        assertThat(krw.path("paymentMethods")).isEqualTo(json.readTree("""
            [
              {"method":"CARD","approvalCount":3,"grossApprovedAmount":110000},
              {"method":"EASY_PAY","approvalCount":3,"grossApprovedAmount":60000}
            ]
            """));
        var usd = currencies.get(1);
        assertThat(usd.path("currency").asString()).isEqualTo("USD");
        assertThat(usd.path("totals").path("grossAmount").asLong()).isEqualTo(6_000);
        assertThat(usd.path("totals").path("refundedAmount").asLong()).isEqualTo(300);
        assertThat(usd.path("totals").path("netAmount").asLong()).isEqualTo(5_700);
        assertThat(usd.path("paymentMethods")).isEqualTo(json.readTree("""
            [{"method":"CARD","approvalCount":4,"grossApprovedAmount":9000}]
            """));
    }

    @Test
    void requestedWeeklyReportReconcilesClaimCountsAndRefundsByCurrencyAndShippingScope() {
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        var properties = new SalesReportProperties(true, seoul, 2, true);
        var clock = Clock.fixed(FIRST_RUN, ZoneOffset.UTC);
        var orders = mock(OrderSalesSummaryClient.class);
        var payments = mock(PaymentApprovalSummaryClient.class);
        var categories = mock(ProductCategoryClient.class);
        var sources = new SalesReportSourceClientAdapter(orders, payments, categories,
            new SalesReportSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

        // 같은 KRW 안에서도 국내 부분취소와 해외 환불 대기 반품을 따로 세고, USD 해외는 센트로 보존한다.
        stubSalesDay(orders, payments, Instant.parse("2026-11-26T15:00:00Z"), Instant.parse("2026-11-27T15:00:00Z"), List.of(
            salesGroup("KRW", "DOMESTIC", 2, 49_000, 2_000, 6_000, 1, 0),
            salesGroup("KRW", "INTERNATIONAL", 1, 22_000, 2_000, 0, 0, 1),
            salesGroup("USD", "INTERNATIONAL", 1, 3_700, 500, 725, 0, 1)), List.of(
            new Product("7301", "합성 상품", 4L, new Money(71_000L, "KRW"), 3L),
            new Product("7301", "합성 상품", 1L, new Money(3_700L, "USD"), 1L)));
        stubSalesDay(orders, payments, Instant.parse("2026-11-27T15:00:00Z"), Instant.parse("2026-11-28T15:00:00Z"), List.of(
            salesGroup("KRW", "DOMESTIC", 1, 23_000, 2_000, 0, 0, 0),
            salesGroup("KRW", "INTERNATIONAL", 1, 10_500, 1_500, 3_000, 0, 1),
            salesGroup("USD", "INTERNATIONAL", 2, 4_500, 500, 1_000, 1, 0)), List.of(
            new Product("7301", "합성 상품", 2L, new Money(33_500L, "KRW"), 2L),
            new Product("7301", "합성 상품", 3L, new Money(4_500L, "USD"), 2L)));
        when(categories.getCategories(List.of(7301L))).thenReturn(Response.success(new ProductCategoryInternalResponse(List.of())));

        var collect = new SalesDailyAggregateJobProcessor(properties, sources, writer, json, clock);
        collect.execute(attempt(22011L, "{\"date\":\"%s\"}".formatted(OTHER_DAY), 1, FIRST_RUN));
        collect.execute(attempt(22012L, "{\"date\":\"%s\"}".formatted(DAY), 1, FIRST_RUN));

        assertThat(summaries.findAll()).extracting(SalesDailySummaryEntity::getSalesDate, SalesDailySummaryEntity::getCurrency,
            SalesDailySummaryEntity::getShippingScope, SalesDailySummaryEntity::getGrossAmount, SalesDailySummaryEntity::getRefundedAmount,
            SalesDailySummaryEntity::getNetAmount, SalesDailySummaryEntity::getCancellationOrderCount, SalesDailySummaryEntity::getReturnOrderCount)
            .containsExactlyInAnyOrder(
                tuple(OTHER_DAY, "KRW", "DOMESTIC", 51_000L, 6_000L, 45_000L, 1L, 0L),
                tuple(OTHER_DAY, "KRW", "INTERNATIONAL", 24_000L, 0L, 24_000L, 0L, 1L),
                tuple(OTHER_DAY, "USD", "INTERNATIONAL", 4_200L, 725L, 3_475L, 0L, 1L),
                tuple(DAY, "KRW", "DOMESTIC", 25_000L, 0L, 25_000L, 0L, 0L),
                tuple(DAY, "KRW", "INTERNATIONAL", 12_000L, 3_000L, 9_000L, 0L, 1L),
                tuple(DAY, "USD", "INTERNATIONAL", 5_000L, 1_000L, 4_000L, 1L, 0L));
        clearInvocations(orders, payments, categories);

        var reportJob = new SalesReportJobProcessor(properties, reportStore, ids, json, clock);
        String payload = """
            {"period":"WEEKLY","date":"%s","source":"REQUESTED"}
            """.formatted(DAY);
        var outcome = reportJob.execute(attempt(22013L, payload, 1, FIRST_RUN));
        long reportId = Long.parseLong(json.readTree(outcome.resultJson()).path("reportId").asString());
        var saved = reportStore.get(reportId);
        var content = json.treeToValue(saved.result(), SalesReportContent.class);

        assertThat(saved.source()).isEqualTo(SalesReport.Source.REQUESTED);
        assertThat(saved.periodType()).isEqualTo(SalesReportPeriod.Type.WEEKLY);
        assertThat(saved.startDate()).isEqualTo(LocalDate.of(2026, 11, 23));
        assertThat(saved.endDate()).isEqualTo(LocalDate.of(2026, 11, 29));
        assertThat(content.currencies()).extracting(SalesReportContent.CurrencySection::currency).containsExactly("KRW", "USD");
        var krw = content.currencies().getFirst();
        assertThat(krw.totals()).usingRecursiveComparison().withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(new SalesReportContent.Totals(
            5, 112_000, 9_000, 103_000, 22_400L, 1, 2, new BigDecimal("0.2000"), new BigDecimal("0.4000")));
        assertThat(krw.shippingScopes()).containsExactly(
            new SalesReportContent.ShippingScopeTotal("DOMESTIC", 3, 76_000, 6_000, 70_000),
            new SalesReportContent.ShippingScopeTotal("INTERNATIONAL", 2, 36_000, 3_000, 33_000));
        assertThat(krw.dailyNetSales()).containsExactly(
            new SalesReportContent.DailyNetSale(OTHER_DAY.toString(), 69_000), new SalesReportContent.DailyNetSale(DAY.toString(), 34_000));
        assertThat(krw.topProducts()).containsExactly(new SalesReportContent.TopProduct(1, "7301", "합성 상품", 6, 104_500, 5));

        var usd = content.currencies().getLast();
        assertThat(usd.totals()).usingRecursiveComparison().withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(new SalesReportContent.Totals(
            3, 9_200, 1_725, 7_475, 3_067L, 1, 1, new BigDecimal("0.3333"), new BigDecimal("0.3333")));
        assertThat(usd.shippingScopes()).containsExactly(new SalesReportContent.ShippingScopeTotal("INTERNATIONAL", 3, 9_200, 1_725, 7_475));
        assertThat(usd.dailyNetSales()).containsExactly(
            new SalesReportContent.DailyNetSale(OTHER_DAY.toString(), 3_475), new SalesReportContent.DailyNetSale(DAY.toString(), 4_000));
        assertThat(usd.topProducts()).containsExactly(new SalesReportContent.TopProduct(1, "7301", "합성 상품", 4, 8_200, 3));
        verifyNoInteractions(orders, payments, categories);
    }

    @Test
    void weeklyReportStoresProductTotalsUnderTheLatestConfirmedOrMissingCategory() {
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        var properties = new SalesReportProperties(true, seoul, 2, true);
        var firstClock = Clock.fixed(FIRST_RUN, ZoneOffset.UTC);
        var laterClock = Clock.fixed(SECOND_RUN, ZoneOffset.UTC);
        var orders = mock(OrderSalesSummaryClient.class);
        var payments = mock(PaymentApprovalSummaryClient.class);
        var categories = mock(ProductCategoryClient.class);
        var sources = new SalesReportSourceClientAdapter(orders, payments, categories,
            new SalesReportSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

        Instant firstDayStart = OTHER_DAY.atStartOfDay(seoul).toInstant();
        Instant lastDayStart = DAY.atStartOfDay(seoul).toInstant();
        Instant lastDayEnd = DAY.plusDays(1).atStartOfDay(seoul).toInstant();
        stubSalesDay(orders, payments, firstDayStart, lastDayStart, List.of(salesGroup("KRW", "DOMESTIC", 3, 57_000, 2_000, 0, 0, 0)),
            List.of(new Product("7301", "집계 당시 저고리", 2L, new Money(24_000L, "KRW"), 2L),
                new Product("7302", "합성 카디건", 1L, new Money(11_000L, "KRW"), 1L),
                new Product("7303", "합성 치마", 1L, new Money(7_000L, "KRW"), 1L),
                new Product("7304", "합성 조끼", 3L, new Money(15_000L, "KRW"), 2L)));
        stubSalesDay(orders, payments, lastDayStart, lastDayEnd, List.of(salesGroup("KRW", "DOMESTIC", 3, 52_000, 2_000, 0, 0, 0)),
            List.of(new Product("7301", "합성 저고리", 1L, new Money(13_000L, "KRW"), 1L),
                new Product("7302", "합성 카디건", 2L, new Money(21_000L, "KRW"), 2L),
                new Product("7303", "합성 치마", 1L, new Money(8_000L, "KRW"), 1L),
                new Product("7304", "합성 조끼", 2L, new Money(10_000L, "KRW"), 2L)));
        List<Long> productIds = List.of(7301L, 7302L, 7303L, 7304L);
        var vestCategory = new ProductCategoryInternalResponse.Item("7304", "1022", "조끼", "1002", "겉옷");
        when(categories.getCategories(productIds)).thenReturn(
            Response.success(new ProductCategoryInternalResponse(List.of(
                new ProductCategoryInternalResponse.Item("7302", "1021", "카디건", "1002", "겉옷"), vestCategory))),
            Response.success(new ProductCategoryInternalResponse(List.of(
                new ProductCategoryInternalResponse.Item("7301", "1011", "저고리", "1001", "상의"), vestCategory))));

        // 최신 판매일의 분류가 나중에 저장한 과거 판매일의 분류보다 우선한다.
        var collectLatest = new SalesDailyAggregateJobProcessor(properties, sources, writer, json, firstClock);
        var collectEarlier = new SalesDailyAggregateJobProcessor(properties, sources, writer, json, laterClock);
        collectLatest.execute(attempt(22021L, "{\"date\":\"%s\"}".formatted(DAY), 1, FIRST_RUN));
        collectEarlier.execute(attempt(22022L, "{\"date\":\"%s\"}".formatted(OTHER_DAY), 1, SECOND_RUN));
        verify(categories, times(2)).getCategories(productIds);
        assertThat(products.findAll()).extracting(SalesDailyProductEntity::getSalesDate, SalesDailyProductEntity::getProductId,
            SalesDailyProductEntity::getCategoryId, SalesDailyProductEntity::getCategoryName,
            SalesDailyProductEntity::getRootCategoryId, SalesDailyProductEntity::getRootCategoryName)
            .containsExactlyInAnyOrder(
                tuple(OTHER_DAY, 7301L, 1011L, "저고리", 1001L, "상의"),
                tuple(OTHER_DAY, 7302L, null, null, null, null),
                tuple(OTHER_DAY, 7303L, null, null, null, null),
                tuple(OTHER_DAY, 7304L, 1022L, "조끼", 1002L, "겉옷"),
                tuple(DAY, 7301L, null, null, null, null),
                tuple(DAY, 7302L, 1021L, "카디건", 1002L, "겉옷"),
                tuple(DAY, 7303L, null, null, null, null),
                tuple(DAY, 7304L, 1022L, "조끼", 1002L, "겉옷"));
        clearInvocations(orders, payments, categories);

        var reportJob = new SalesReportJobProcessor(properties, reportStore, ids, json, laterClock);
        String payload = "{\"period\":\"WEEKLY\",\"date\":\"%s\",\"source\":\"REQUESTED\"}".formatted(DAY);
        var outcome = reportJob.execute(attempt(22023L, payload, 1, SECOND_RUN));
        long reportId = Long.parseLong(json.readTree(outcome.resultJson()).path("reportId").asString());
        var saved = reportStore.get(reportId);
        var content = json.treeToValue(saved.result(), SalesReportContent.class);
        assertThat(content.currencies()).extracting(SalesReportContent.CurrencySection::currency).containsExactly("KRW");
        var krw = content.currencies().getFirst();
        assertThat(krw.topProducts()).containsExactly(
            new SalesReportContent.TopProduct(1, "7301", "합성 저고리", 3, 37_000, 3),
            new SalesReportContent.TopProduct(2, "7302", "합성 카디건", 3, 32_000, 3),
            new SalesReportContent.TopProduct(3, "7304", "합성 조끼", 5, 25_000, 4),
            new SalesReportContent.TopProduct(4, "7303", "합성 치마", 2, 15_000, 2));
        assertThat(saved.result().path("currencies").get(0).path("categories")).isEqualTo(json.readTree("""
            [
              {"rootCategoryId":"1002","rootCategoryName":"겉옷","classified":true,"quantity":8,"lineAmount":57000},
              {"rootCategoryId":null,"rootCategoryName":null,"classified":false,"quantity":5,"lineAmount":52000}
            ]
            """));
        assertThat(krw.categories().stream().mapToLong(SalesReportContent.CategoryTotal::lineAmount).sum())
            .isEqualTo(krw.topProducts().stream().mapToLong(SalesReportContent.TopProduct::lineAmount).sum());
        assertThat(content.sourceDefinitionVersions()).containsExactly("v1");
        verifyNoInteractions(orders, payments, categories);
    }

    private static void stubSalesDay(OrderSalesSummaryClient orders, PaymentApprovalSummaryClient payments, Instant from, Instant to,
                                     List<Group> groups, List<Product> products) {
        when(orders.summarize(from.toString(), to.toString()))
            .thenReturn(Response.success(new OrderSalesSummaryInternalResponse(from, to, "v1", groups, products, false)));
        when(payments.summarize(from.toString(), to.toString()))
            .thenReturn(Response.success(new PaymentApprovalSummaryInternalResponse(from, to, List.of())));
    }

    private static Group salesGroup(String currency, String shippingScope, long orderCount, long items, long shipping, long refund,
                                    long cancellationCount, long returnCount) {
        long gross = items + shipping;
        return new Group(shippingScope, orderCount, new Money(items, currency), new Money(shipping, currency), new Money(gross, currency),
            new Money(refund, currency), new Money(gross - refund, currency), cancellationCount, returnCount);
    }

    @Test
    void explicitDateReplayAcrossSeoulMidnightKeepsItsRowsAndRecoversWithoutChangingTheSavedReport() {
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        LocalDate nextDate = DAY.plusDays(1);
        Instant beforeMidnight = Instant.parse("2026-11-29T14:59:59Z");
        Instant afterMidnight = Instant.parse("2026-11-29T15:00:01Z");
        Instant dayStart = Instant.parse("2026-11-27T15:00:00Z");
        Instant nextStart = Instant.parse("2026-11-28T15:00:00Z");
        Instant nextEnd = Instant.parse("2026-11-29T15:00:00Z");
        var properties = new SalesReportProperties(true, seoul, 2, true);
        var sources = mock(SalesReportSourcePort.class);
        var originalOrders = replayOrders(50_000, 0);
        var correctedOrders = replayOrders(50_000, 5_000);
        when(sources.summarizeOrders(dayStart, nextStart)).thenReturn(originalOrders, correctedOrders, correctedOrders);
        when(sources.summarizeOrders(nextStart, nextEnd)).thenReturn(replayOrders(60_000, 0));
        var approvals = new PaymentApprovalSummaryQueryResult(List.of(
            new PaymentApprovalSummaryQueryResult.Group("KRW", "CARD", 2, 70_000),
            new PaymentApprovalSummaryQueryResult.Group("USD", "PAYPAL", 1, 4_000)
        ));
        when(sources.summarizeApprovals(dayStart, nextStart)).thenReturn(approvals)
            .thenThrow(SalesReportRemoteFailure.unavailable()).thenReturn(approvals);
        when(sources.summarizeApprovals(nextStart, nextEnd)).thenReturn(new PaymentApprovalSummaryQueryResult(List.of(
            new PaymentApprovalSummaryQueryResult.Group("KRW", "CARD", 2, 80_000),
            new PaymentApprovalSummaryQueryResult.Group("USD", "PAYPAL", 1, 4_000)
        )));
        when(sources.findProductCategories(List.of(7301L))).thenReturn(List.of(new ProductCategoryQueryResult(7301, 1011, "합성 분류", 1001, "합성 상위")));

        var initial = new SalesDailyAggregateJobProcessor(properties, sources, writer, json, Clock.fixed(beforeMidnight, ZoneOffset.UTC));
        var replay = new SalesDailyAggregateJobProcessor(properties, sources, writer, json, Clock.fixed(afterMidnight, ZoneOffset.UTC));
        long aggregateJobId = 22001L;
        String dayPayload = "{\"date\":\"%s\"}".formatted(DAY);
        var first = initial.execute(attempt(aggregateJobId, dayPayload, 1, beforeMidnight));
        assertThat(json.readTree(first.resultJson()).path("fromDate").asString()).isEqualTo(DAY.toString());
        assertThat(json.readTree(first.resultJson()).path("toDate").asString()).isEqualTo(DAY.toString());
        var initialContent = dailyContent(DAY, seoul);
        assertGroups(initialContent, 50_000, 0);

        var reportJob = new SalesReportJobProcessor(properties, reportStore, ids, json,
            Clock.fixed(beforeMidnight, ZoneOffset.UTC));
        var outcome = reportJob.execute(attempt(22002L, "{\"period\":\"DAILY\",\"date\":\"%s\"}".formatted(DAY), 1, beforeMidnight));
        long reportId = Long.parseLong(json.readTree(outcome.resultJson()).path("reportId").asString());
        var saved = reportStore.get(reportId);
        assertThat(saved.startDate()).isEqualTo(DAY);
        assertThat(saved.result()).isEqualTo(json.readTree(json.writeValueAsString(initialContent)));

        assertThatThrownBy(() -> replay.execute(attempt(aggregateJobId, dayPayload, 2, afterMidnight)))
            .isInstanceOfSatisfying(JobExecutionException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo("SALES_REPORT_SOURCE_UNAVAILABLE");
                assertThat(failure.isRetryable()).isTrue();
            });
        assertThat(dailyContent(DAY, seoul)).isEqualTo(initialContent);
        assertReplayRowCounts(1);

        var recovered = replay.execute(attempt(aggregateJobId, dayPayload, 3, afterMidnight));
        assertThat(recovered.resultJson()).isEqualTo(first.resultJson());
        assertReplayRowCounts(1);
        var correctedContent = dailyContent(DAY, seoul);
        assertGroups(correctedContent, 50_000, 5_000);
        assertThat(reportStore.get(reportId)).isEqualTo(saved);

        var following = replay.execute(attempt(22003L, "{\"date\":\"%s\"}".formatted(nextDate), 1, afterMidnight));
        assertThat(json.readTree(following.resultJson()).path("fromDate").asString()).isEqualTo(nextDate.toString());
        assertThat(json.readTree(following.resultJson()).path("toDate").asString()).isEqualTo(nextDate.toString());
        assertReplayRowCounts(2);
        assertGroups(dailyContent(nextDate, seoul), 60_000, 0);
        assertThat(dailyContent(DAY, seoul)).isEqualTo(correctedContent);
        assertThat(reportStore.get(reportId)).isEqualTo(saved);
        verify(sources, times(3)).summarizeOrders(dayStart, nextStart);
        verify(sources, times(3)).summarizeApprovals(dayStart, nextStart);
        verify(sources).summarizeOrders(nextStart, nextEnd);
        verify(sources).summarizeApprovals(nextStart, nextEnd);
    }

    private static JobExecution attempt(long jobId, String payload, int attempt, Instant startedAt) {
        var execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(jobId);
        when(execution.payloadJson()).thenReturn(payload);
        when(execution.attempt()).thenReturn(attempt);
        when(execution.startedAt()).thenReturn(startedAt);
        return execution;
    }

    private static OrderSalesSummaryQueryResult replayOrders(long domesticGross, long domesticRefund) {
        return new OrderSalesSummaryQueryResult("v1", List.of(
            new OrderSalesSummaryQueryResult.Group("KRW", "DOMESTIC", 1, domesticGross - 2_000, 2_000, domesticGross,
                domesticRefund, domesticGross - domesticRefund, domesticRefund == 0 ? 0 : 1, 0),
            new OrderSalesSummaryQueryResult.Group("KRW", "INTERNATIONAL", 1, 18_000, 2_000, 20_000, 0, 20_000, 0, 0),
            new OrderSalesSummaryQueryResult.Group("USD", "INTERNATIONAL", 1, 3_500, 500, 4_000, 0, 4_000, 0, 0)
        ), List.of(
            new OrderSalesSummaryQueryResult.Product(7301, "KRW", "합성 상품", 2, domesticGross + 16_000, 2),
            new OrderSalesSummaryQueryResult.Product(7301, "USD", "합성 상품", 1, 3_500, 1)
        ), false);
    }

    private SalesReportContent dailyContent(LocalDate day, ZoneId zone) {
        var period = SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, day);
        var rows = reportStore.readGenerationRows(period);
        return SalesReportContent.assemble(period, zone, rows.current(), rows.previousSummaries(), true);
    }

    private static void assertGroups(SalesReportContent content, long domesticGross, long domesticRefund) {
        assertThat(content.missingDates()).isEmpty();
        assertThat(content.currencies()).extracting(section -> section.currency(), section -> section.totals().netAmount())
            .containsExactly(tuple("KRW", domesticGross - domesticRefund + 20_000), tuple("USD", 4_000L));
        var krw = content.currencies().getFirst();
        assertThat(krw.shippingScopes()).extracting(SalesReportContent.ShippingScopeTotal::shippingScope, SalesReportContent.ShippingScopeTotal::grossAmount,
            SalesReportContent.ShippingScopeTotal::refundedAmount, SalesReportContent.ShippingScopeTotal::netAmount)
            .containsExactly(tuple("DOMESTIC", domesticGross, domesticRefund, domesticGross - domesticRefund),
                tuple("INTERNATIONAL", 20_000L, 0L, 20_000L));
        assertThat(krw.totals().cancellationOrderCount()).isEqualTo(domesticRefund == 0 ? 0 : 1);
        assertThat(krw.topProducts()).singleElement().satisfies(row -> assertThat(row.lineAmount()).isEqualTo(domesticGross + 16_000));
        assertThat(krw.paymentMethods()).containsExactly(new SalesReportContent.PaymentMethodTotal("CARD", 2, domesticGross + 20_000));
        var usd = content.currencies().getLast();
        assertThat(usd.shippingScopes()).singleElement().satisfies(row -> assertThat(row.shippingScope()).isEqualTo("INTERNATIONAL"));
        assertThat(usd.topProducts()).singleElement().satisfies(row -> assertThat(row.lineAmount()).isEqualTo(3_500));
        assertThat(usd.paymentMethods()).containsExactly(new SalesReportContent.PaymentMethodTotal("PAYPAL", 1, 4_000));
    }

    private void assertReplayRowCounts(int days) {
        assertThat(summaries.count()).isEqualTo(3L * days);
        assertThat(products.count()).isEqualTo(2L * days);
        assertThat(paymentMethods.count()).isEqualTo(2L * days);
        assertThat(reports.count()).isOne();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {

        @Bean
        SnowflakeIdGenerator salesReportSnowflake() {
            return new SnowflakeIdGenerator(1, 1);
        }

        @Bean
        JsonMapper salesReportJson() {
            return JsonMapper.builder().build();
        }
    }

    private static SalesReport salesReport(long id, SalesReportPeriod.Type periodType, LocalDate day, SalesReport.Source source, Long jobId) {
        return new SalesReport(id, SalesReportPeriod.containing(periodType, day), source, jobId, "v1", "{\"currencies\":[],\"notices\":[\"카테고리는 지금 기준입니다.\"]}",
            Instant.parse("2026-11-29T22:00:00Z").plusSeconds(id));
    }

    @Test
    void salesReportsAreStoredAsHistoryAndListedNewestFirstWithoutTheResult() {
        SalesReport first = salesReport(101L, SalesReportPeriod.Type.DAILY, DAY, SalesReport.Source.SCHEDULED, 9001L);
        transactions.executeWithoutResult(status -> {
            reportAdapter.insert(first, false);
            reportAdapter.insert(salesReport(102L, SalesReportPeriod.Type.WEEKLY, DAY, SalesReport.Source.SCHEDULED, 9002L), false);
            reportAdapter.insert(salesReport(103L, SalesReportPeriod.Type.DAILY, DAY, SalesReport.Source.REQUESTED, null), false);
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
