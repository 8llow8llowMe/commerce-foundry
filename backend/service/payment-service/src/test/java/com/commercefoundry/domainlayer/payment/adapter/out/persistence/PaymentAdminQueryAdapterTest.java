package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import static com.commercefoundry.domainlayer.payment.support.PaymentAdminQueryFixtures.entity;
import static com.commercefoundry.domainlayer.payment.support.PaymentAdminQueryFixtures.ID;
import static com.commercefoundry.domainlayer.payment.support.PaymentAdminQueryFixtures.externalRefundCancellations;
import static com.commercefoundry.domainlayer.payment.support.PaymentAdminQueryFixtures.externalRefundPayments;
import static com.commercefoundry.domainlayer.payment.support.PaymentAdminQueryFixtures.refundHistoryPayments;
import static com.commercefoundry.domainlayer.payment.support.PaymentAdminQueryFixtures.refundHistoryCancellations;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.PaymentCancelEntity;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.UnreconciledRefundEvidenceEntity;
import com.commercefoundry.domainlayer.payment.application.port.out.query.PaymentAdminExternalRefundQueryResult;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence.Statement;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.custom.PaymentAdminCustomRepositoryImpl;
import com.commercefoundry.domainlayer.payment.application.model.PaymentAdminSearchCriteria;
import com.commercefoundry.domainlayer.payment.application.model.PaymentAdminStatusFilter;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentAdminQueryPort;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.global.config.PaymentServiceFeaturesConfig;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import org.junit.jupiter.api.Test;
import org.hibernate.SessionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=payment",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "spring.jpa.properties.hibernate.generate_statistics=true"})
@Import({QuerydslConfigurer.class, PaymentServiceFeaturesConfig.class, PaymentAdminCustomRepositoryImpl.class, PaymentAdminQueryAdapter.class})
class PaymentAdminQueryAdapterTest {
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PaymentRepositoryTestPostgres.instance();
    @Autowired private TestEntityManager em;
    @Autowired private PaymentAdminQueryPort port;

    @Test
    void postgresFiltersSortingAndCountUseSamePredicates() {
        em.persist(entity(1, PaymentStatus.UNKNOWN, false));
        em.persist(entity(2, PaymentStatus.UNKNOWN, false));
        em.persist(entity(3, PaymentStatus.DONE, true));
        em.flush();
        em.clear();
        var page = port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.UNKNOWN, null, false, 0, 1));
        assertThat(page.getContent()).singleElement().satisfies(row -> assertThat(row.orderId()).isEqualTo(102L));
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.UNKNOWN, null, false, 9, 1)).getTotalElements()).isEqualTo(2);
        assertThat(port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.UNKNOWN, 103L, false, 0, 20)).getContent()).isEmpty();
    }

    @Test
    void postgresExistsCorrelatesRejectedHistoryWithoutDuplicatesOrCurrentStatusReplacement() {
        refundHistoryPayments().forEach(em::persist);
        refundHistoryCancellations().forEach(em::persist);
        em.flush();
        em.clear();
        var stats = em.getEntityManager().getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        var history = port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.REFUND_FAILED, null, false, 0, 20));
        assertThat(history.getContent()).extracting(row -> row.paymentId()).containsExactly(ID + 2, ID + 1);
        assertThat(history.getContent().getFirst().status()).isEqualTo(PaymentStatus.CANCELED);
        assertThat(history.getTotalElements()).isEqualTo(2);
        assertThat(stats.getPrepareStatementCount()).isEqualTo(2);
        assertThat(stats.getEntityUpdateCount()).isZero();
        assertThat(stats.getEntityInsertCount()).isZero();
        assertThat(stats.getEntityDeleteCount()).isZero();
        var one = port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.REFUND_FAILED, 101L, false, 0, 20));
        assertThat(one.getContent()).singleElement().satisfies(row -> assertThat(row.status()).isEqualTo(PaymentStatus.DONE));
        assertThat(one.getTotalElements()).isEqualTo(1);
        assertThat(port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.REFUND_FAILED, null, null, 0, 20)).getTotalElements()).isEqualTo(3);
        assertThat(port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.REFUND_FAILED, null, true, 0, 20)).getContent()).singleElement();
        assertThat(port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.REFUND_FAILED, 103L, false, 0, 20)).getContent()).isEmpty();
        var first = port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.REFUND_FAILED, null, false, 0, 1));
        assertThat(first.getContent()).singleElement().satisfies(row -> assertThat(row.paymentId()).isEqualTo(ID + 2));
        var later = port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.REFUND_FAILED, null, false, 4, 1));
        assertThat(later.getContent()).isEmpty();
        assertThat(later.getTotalElements()).isEqualTo(2);
        assertThat(port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.CANCELED, null, false, 0, 20)).getContent()).singleElement();
        assertThat(port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.FAILED, null, false, 0, 20)).getContent()).singleElement()
            .satisfies(row -> assertThat(row.paymentId()).isEqualTo(ID + 5));
    }

    @Test
    void postgresExternalRefundFilterAndGroupedTotalsReadOnlyExternalRefundRows() {
        externalRefundPayments().forEach(em::persist);
        externalRefundCancellations().forEach(em::persist);
        em.flush();
        em.clear();
        var external = port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.EXTERNAL_REFUNDED, null, null, 0, 20));
        assertThat(external.getContent()).extracting(row -> row.paymentId()).containsExactly(ID + 4, ID + 3, ID + 2, ID + 1);
        assertThat(external.getTotalElements()).isEqualTo(4);
        assertThat(port.search(new PaymentAdminSearchCriteria(PaymentAdminStatusFilter.REFUND_FAILED, null, null, 0, 20)).getContent())
            .extracting(row -> row.paymentId()).containsExactly(ID + 5, ID + 4);

        var stats = em.getEntityManager().getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        List<PaymentAdminExternalRefundQueryResult> totals = port.findExternalRefundTotals(List.of(ID + 1, ID + 2, ID + 3, ID + 4, ID + 5, ID + 6));
        assertThat(stats.getPrepareStatementCount()).isEqualTo(1);
        assertThat(totals).extracting(PaymentAdminExternalRefundQueryResult::paymentId, PaymentAdminExternalRefundQueryResult::status,
                PaymentAdminExternalRefundQueryResult::amount, PaymentAdminExternalRefundQueryResult::currency)
            .containsExactlyInAnyOrder(
                tuple(ID + 1, PaymentCancel.Status.EXTERNAL_PG_REFUNDED, 500L, CurrencyCode.KRW),
                tuple(ID + 1, PaymentCancel.Status.OFF_PG_REFUNDED, 500L, CurrencyCode.KRW),
                tuple(ID + 2, PaymentCancel.Status.OFF_PG_REFUNDED, 700L, CurrencyCode.KRW),
                tuple(ID + 3, PaymentCancel.Status.EXTERNAL_PG_REFUNDED, 400L, CurrencyCode.KRW),
                tuple(ID + 4, PaymentCancel.Status.OFF_PG_REFUNDED, 50L, CurrencyCode.KRW));
        assertThat(port.findExternalRefundTotals(List.of(ID + 5, ID + 6))).isEmpty();
        stats.clear();
        assertThat(port.findExternalRefundTotals(List.of())).isEmpty();
        assertThat(stats.getPrepareStatementCount()).isZero();
    }

    @Test
    void postgresTotalsCountOnlyRowsWithEvidenceAsUnreconciledInOneQuery() {
        externalRefundPayments().forEach(em::persist);
        externalRefundCancellations().forEach(em::persist);
        // 결제 1 의 PG 밖 환불 두 건 중 14 만 결제사 대조 없이 기록했다 (#879)
        em.persist(PaymentCancelEntity.from(new PaymentCancel(14, ID + 1, Money.of(120, CurrencyCode.KRW), PaymentCancel.Status.OFF_PG_REFUNDED)));
        em.persist(new UnreconciledRefundEvidenceEntity(new UnreconciledRefundEvidence(14, ID + 1,
            new Statement(71, "합성 환불 사유", LocalDate.parse("2026-11-02"), "TEST-0001"), Instant.parse("2026-11-02T00:00:00Z"))));
        em.flush();
        em.clear();
        var stats = em.getEntityManager().getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        var totals = port.findExternalRefundTotals(List.of(ID + 1, ID + 2));

        assertThat(stats.getPrepareStatementCount()).isEqualTo(1);
        assertThat(totals).containsExactlyInAnyOrder(
            new PaymentAdminExternalRefundQueryResult(ID + 1, PaymentCancel.Status.EXTERNAL_PG_REFUNDED, 500, 0, CurrencyCode.KRW),
            new PaymentAdminExternalRefundQueryResult(ID + 1, PaymentCancel.Status.OFF_PG_REFUNDED, 620, 120, CurrencyCode.KRW),
            new PaymentAdminExternalRefundQueryResult(ID + 2, PaymentCancel.Status.OFF_PG_REFUNDED, 700, 0, CurrencyCode.KRW));
    }
}
