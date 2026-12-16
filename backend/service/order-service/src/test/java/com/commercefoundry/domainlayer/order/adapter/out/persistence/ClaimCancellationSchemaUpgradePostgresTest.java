package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 직전 운영 형태(동결 7c5c0a6f 스냅숏 + C2b ALTER = develop 84eee730 의 스냅숏)에 반품 행을 넣고 1단계 {@code ddl/claim-cancellation.sql} →
 * 이전 앱 모양의 INSERT(attempt_count 생략) → 2단계 {@code ddl/claim-cancellation-cleanup.sql} → #17 A1 {@code ddl/claim-admin-decision.sql} →
 * #17 B1 {@code ddl/claim-return-approval.sql} → #17 B2c {@code ddl/claim-return-fault.sql} → … → #722 {@code ddl/order-return-reapply-grace.sql} →
 * #695 PR-2 {@code ddl/claim-decision-order-settlement.sql} 을 적용한 뒤
 * 엔티티 검증({@code validate})이 통과하고, claim · claim_item · claim_decision · orders 의 열 · 제약 · 인덱스 · 코멘트가 새 스냅숏({@code ddl/order-schema.sql})으로
 * 만든 DB 와 같은지 본다.
 */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(QuerydslConfigurer.class)
@TestPropertySource(properties = {"spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false"})
class ClaimCancellationSchemaUpgradePostgresTest {
    private static final long LEGACY_CLAIM_ID = 11L;
    private static final long ROLLING_CLAIM_ID = 14L;
    private static final long LEGACY_ORDER_ID = 31L;
    private static final long ROLLING_ORDER_ID = 32L;
    private static final long LEGACY_DECISION_CLAIM_ID = 41L;
    private static final String SHAPE_TABLES = "'claim', 'claim_item', 'claim_decision', 'orders'";

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = upgradedDatabase();
    @Autowired JdbcTemplate jdbc;

    private static PostgreSQLContainer upgradedDatabase() {
        PostgreSQLContainer database = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema-c2a-7c5c0a6f.sql");
        try {
            database.start();
            var source = new DriverManagerDataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword());
            run(source, "ddl/order-payment-c2b-restoration.sql");
            var jdbc = new JdbcTemplate(source);
            jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, version, created_at, updated_at) "
                + "values (?, 100, ?, 'RETURN', 'REQUESTED', 0, now(), now())", LEGACY_CLAIM_ID, UUID.randomUUID());
            jdbc.update("insert into orders.claim_item (id, claim_id, order_item_id, quantity, reason, created_at, updated_at) "
                + "values (12, ?, 13, 1, 'DEFECTIVE', now(), now())", LEGACY_CLAIM_ID);
            run(source, "ddl/claim-cancellation.sql");
            // 1단계와 2단계 사이 — 롤링 배포 중 이전 앱은 새 열을 모르는 INSERT 를 한다(attempt_count 생략). DEFAULT 0 이 받아야 한다
            jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, version, created_at, updated_at) "
                + "values (?, 101, ?, 'RETURN', 'REQUESTED', 0, now(), now())", ROLLING_CLAIM_ID, UUID.randomUUID());
            run(source, "ddl/claim-cancellation-cleanup.sql");
            run(source, "ddl/claim-admin-decision.sql");
            // 새 nullable 열을 모르는 이전 앱의 INSERT와 UPDATE도 결정 없는 기존 행을 보존한다.
            jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, attempt_count, version, created_at, updated_at) "
                + "values (16, 103, ?, 'RETURN', 'REQUESTED', 0, 0, now(), now())", UUID.randomUUID());
            jdbc.update("update orders.claim set version = version + 1 where id = ?", LEGACY_CLAIM_ID);
            run(source, "ddl/claim-return-approval.sql");
            RestorationSchemaMigration.run(source);
            run(source, "ddl/order-abandoned-confirmation.sql");
            // #17 B1 뒤 롤링 · 롤백 중 승인 칸을 모르는 B1 이전 앱의 반품 INSERT · UPDATE 도 새 check 를 통과한다
            jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, attempt_count, version, created_at, updated_at) "
                + "values (17, 104, ?, 'RETURN', 'REQUESTED', 0, 0, now(), now())", UUID.randomUUID());
            jdbc.update("update orders.claim set version = version + 1 where id = ?", ROLLING_CLAIM_ID);
            run(source, "ddl/claim-return-fault.sql");
            // #17 B2c 뒤 롤링 · 롤백 중 귀책 칸을 모르는 B2b 앱의 반품 INSERT · UPDATE(승인 칸 없음)도 새 check 를 통과한다
            jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, attempt_count, version, created_at, updated_at) "
                + "values (19, 106, ?, 'RETURN', 'REQUESTED', 0, 0, now(), now())", UUID.randomUUID());
            jdbc.update("update orders.claim set version = version + 1 where id = ?", LEGACY_CLAIM_ID);
            // #727 — 새 관측 테이블뿐이라 기존 클레임 행은 그대로다
            run(source, "ddl/claim-refund-recording-failure.sql");
            run(source, "ddl/manual-refund-reconciliation.sql");
            run(source, "ddl/cart-abandonment-state.sql");
            run(source, "ddl/cart-abandonment-checkout-invalidation.sql");
            run(source, "ddl/claim-decision.sql");
            // #722 — 칸이 생기기 전 주문은 기한 없이(null) 남는다(소급 없음)
            insertOrderWithoutDue(jdbc, LEGACY_ORDER_ID);
            run(source, "ddl/order-return-reapply-grace.sql");
            // 롤링 · 롤백 중 기한 칸을 모르는 이전 앱의 주문 INSERT · UPDATE 도 그대로 받는다
            insertOrderWithoutDue(jdbc, ROLLING_ORDER_ID);
            jdbc.update("update orders.orders set status = 'RETURN_REQUESTED', version = version + 1, updated_at = now() where id = ?", LEGACY_ORDER_ID);
            // #695 PR-2 — 결정 이력 check 에 새 종류를 더한다. 적용 전 행(이전 네 값)은 그대로 남는다
            insertDecision(jdbc, LEGACY_DECISION_CLAIM_ID, "COMPLETION", "RESTORATION_UNCONFIRMED");
            run(source, "ddl/claim-decision-order-settlement.sql");
            // 다시 적용해도 같은 check 다(같은 이름으로 지우고 같은 정의로 만든다) — 아래 모양 비교가 본다
            run(source, "ddl/claim-decision-order-settlement.sql");
            jdbc.execute("create database fresh");
            run(new DriverManagerDataSource(database.getJdbcUrl().replace("/" + database.getDatabaseName(), "/fresh"), database.getUsername(),
                database.getPassword()), "ddl/order-schema.sql");
            return database;
        } catch (RuntimeException | Error failure) {
            database.stop();
            throw failure;
        }
    }

    private static int insertDecision(JdbcTemplate jdbc, long claimId, String kind, String previousFailureCode) {
        return jdbc.update("insert into orders.claim_decision (claim_id, decided_at, decided_by_member_id, kind, previous_failure_code, reason) "
            + "values (?, now(), 9, ?, ?, '운영자 결정')", claimId, kind, previousFailureCode);
    }

    /** #722 이전 앱 모양의 국내 배송 완료 주문 INSERT — 기한 칸({@code auto_confirm_due_at})을 모른다. */
    private static void insertOrderWithoutDue(JdbcTemplate jdbc, long id) {
        jdbc.update("insert into orders.orders (id, member_id, status, items_amount, items_currency, shipping_base_fee_amount, shipping_base_fee_currency, "
            + "shipping_remote_area_surcharge_amount, shipping_remote_area_surcharge_currency, shipping_fee_amount, shipping_fee_currency, "
            + "shipping_free_shipping_applied, shipping_policy_version, shipping_scope, total_amount, total_currency, stock_reservation_id, payment_due_at, "
            + "shipped_at, delivered_at, version, created_at, updated_at) values (?, 7, 'DELIVERED', 10000, 'KRW', 3000, 'KRW', 0, 'KRW', 3000, 'KRW', false, 1, "
            + "'DOMESTIC', 13000, 'KRW', ?, now(), now(), now(), 0, now(), now())", id, id + 1_000);
    }

    private static void run(DataSource source, String script) {
        var populator = new ResourceDatabasePopulator(new ClassPathResource(script));
        populator.setSqlScriptEncoding("UTF-8");
        populator.execute(source);
    }

    private static JdbcTemplate fresh() {
        return new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/fresh"),
            POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    private static List<Map<String, Object>> shape(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
            select 'column' as kind, table_name || '.' || column_name as name,
                   data_type || coalesce('(' || character_maximum_length || ')', '') || ' ' || is_nullable || ' ' || coalesce(column_default, '') as definition
              from information_schema.columns where table_schema = 'orders' and table_name in (%1$s)
            union all
            select 'constraint', rel.relname || '.' || con.conname, pg_get_constraintdef(con.oid)
              from pg_constraint con join pg_class rel on rel.oid = con.conrelid join pg_namespace ns on ns.oid = rel.relnamespace
             where ns.nspname = 'orders' and rel.relname in (%1$s)
            union all
            select 'index', tablename || '.' || indexname, indexdef from pg_indexes where schemaname = 'orders' and tablename in (%1$s)
            union all
            select 'comment', c.table_name || '.' || c.column_name, col_description(('orders.' || c.table_name)::regclass, c.ordinal_position)
              from information_schema.columns c where c.table_schema = 'orders' and c.table_name in (%1$s)
            union all
            select 'comment', relname, obj_description(oid, 'pg_class') from pg_class
             where relnamespace = 'orders'::regnamespace and relname in (%1$s)
            order by 1, 2
            """.formatted(SHAPE_TABLES));
    }

    @Test
    void upgradedClaimTablesMatchFreshSnapshotAndPreserveLegacyReturn() {
        assertThat(shape(jdbc)).isEqualTo(shape(fresh()));
        assertThat(jdbc.queryForObject("select count(*) from orders.claim_decision where claim_id = ?", Long.class, LEGACY_CLAIM_ID)).isZero();
        assertThat(jdbc.queryForMap("select type, status, attempt_count, payment_id, next_attempt_at, failure_code from orders.claim where id = ?",
            LEGACY_CLAIM_ID)).containsEntry("type", "RETURN").containsEntry("status", "REQUESTED").containsEntry("attempt_count", 0)
            .containsEntry("payment_id", null).containsEntry("next_attempt_at", null).containsEntry("failure_code", null);
        assertThat(jdbc.queryForObject("select attempt_count from orders.claim where id = ?", Integer.class, ROLLING_CLAIM_ID))
            .as("1단계 뒤 이전 앱 INSERT 는 DEFAULT 0 으로 들어갔다").isZero();
        assertThat(jdbc.queryForObject("select count(*) from orders.claim where id in (?, ?, 16) and decision_reason is null "
            + "and decided_by_member_id is null and decided_at is null and decision_failure_code is null", Long.class,
            LEGACY_CLAIM_ID, ROLLING_CLAIM_ID)).isEqualTo(3);
        assertThatThrownBy(() -> jdbc.update("update orders.claim set decision_reason = '불완전' where id = ?", LEGACY_CLAIM_ID))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, version, created_at, updated_at) "
            + "values (15, 102, ?, 'RETURN', 'REQUESTED', 0, now(), now())", UUID.randomUUID()))
            .as("2단계 뒤에는 기본값이 없다(스냅숏과 같다)").isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void reapplyGraceMigrationKeepsOrdersWithoutDueAndAcceptsOldAppWrites() {
        // #722 — 칸 추가 전 행 · 이전 앱 INSERT 는 기한 없이(null) 남고, 이전 앱 UPDATE 도 통과한다
        assertThat(jdbc.queryForList("select status from orders.orders where id in (?, ?) and auto_confirm_due_at is null order by id", String.class,
            LEGACY_ORDER_ID, ROLLING_ORDER_ID)).containsExactly("RETURN_REQUESTED", "DELIVERED");
        // 새 앱이 채운 기한(마이크로초)은 이 칸을 모르는 이전 앱의 UPDATE 가 덮지 않는다
        jdbc.update("update orders.orders set auto_confirm_due_at = timestamptz '2026-12-01 00:00:00.123456+00' where id = ?", ROLLING_ORDER_ID);
        jdbc.update("update orders.orders set status = 'PURCHASE_CONFIRMED', version = version + 1, updated_at = now() where id = ?", ROLLING_ORDER_ID);
        assertThat(jdbc.queryForObject("select auto_confirm_due_at = timestamptz '2026-12-01 00:00:00.123456+00' from orders.orders where id = ?", Boolean.class,
            ROLLING_ORDER_ID)).isTrue();
    }

    @Test
    void orderSettlementDecisionMigrationKeepsOldKindsAndAcceptsNewKind() {
        // #695 PR-2 — 적용 전 결정 행은 그대로이고, 새 종류는 직전 실패 코드와 함께만 받는다(ck_claim_decision_fields). 모르는 값은 여전히 막는다
        assertThat(jdbc.queryForList("select kind from orders.claim_decision where claim_id = ?", String.class, LEGACY_DECISION_CLAIM_ID))
            .containsExactly("COMPLETION");
        assertThat(insertDecision(jdbc, 42L, "ORDER_SETTLEMENT", "ORDER_STATUS_UNEXPECTED")).isEqualTo(1);
        assertThatThrownBy(() -> insertDecision(jdbc, 43L, "ORDER_SETTLEMENT", null)).as("직전 실패 코드 없는 주문 정리")
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertDecision(jdbc, 44L, "ORDER_CLEANUP", "ORDER_STATUS_UNEXPECTED")).as("모르는 종류")
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void upgradedChecksAcceptCancellationAndRejectMissingPayment() {
        jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, expected_refund_amount, expected_refund_currency, payment_id, "
            + "attempt_count, next_attempt_at, failure_code, version, created_at, updated_at) values (21, 100, ?, 'CANCELLATION', 'RESTORATION_FAILED', 1000, "
            + "'KRW', 77, 0, null, 'PRODUCT_028', 0, now(), now())", UUID.randomUUID());
        jdbc.update("insert into orders.claim_item (id, claim_id, order_item_id, quantity, reason, created_at, updated_at) "
            + "values (22, 21, 13, 1, 'PAYMENT_ISSUE', now(), now())");
        assertThatThrownBy(() -> jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, attempt_count, version, created_at, updated_at) "
            + "values (23, 100, ?, 'CANCELLATION', 'REQUESTED', 0, 0, now(), now())", UUID.randomUUID()))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void returnApprovalMigrationKeepsLegacyReturnsAndEnforcesApprovalChecks() {
        // #17 B1 — 기존 반품 행은 승인 칸 없이 그대로이고, 승인 칸 없는 승인 · 승인 전 결제 · 취소 승인은 막는다
        assertThat(jdbc.queryForObject("select count(*) from orders.claim where id in (?, ?, 16, 17) and type = 'RETURN' and status = 'REQUESTED' "
            + "and approved_at is null and approved_by_member_id is null and restock is null and deduction_amount is null", Long.class,
            LEGACY_CLAIM_ID, ROLLING_CLAIM_ID)).isEqualTo(4);
        assertThatThrownBy(() -> jdbc.update("update orders.claim set payment_id = 77 where id = ?", LEGACY_CLAIM_ID))
            .as("승인 전 반품의 결제 아이디").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update orders.claim set status = 'APPROVED', payment_id = 77, expected_refund_amount = 900, "
            + "expected_refund_currency = 'KRW', next_attempt_at = now() where id = ?", LEGACY_CLAIM_ID)).as("승인 칸 없는 승인")
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("update orders.claim set status = 'APPROVED', payment_id = 77, expected_refund_amount = 900, expected_refund_currency = 'KRW', "
            + "next_attempt_at = now(), approved_at = now(), approved_by_member_id = 9, restock = true, deduction_amount = 100, return_fault = 'CUSTOMER' "
            + "where id = ?", 17L)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, expected_refund_amount, "
            + "expected_refund_currency, payment_id, attempt_count, version, created_at, updated_at) values (24, 100, ?, 'CANCELLATION', 'APPROVED', 1000, "
            + "'KRW', 77, 0, 0, now(), now())", UUID.randomUUID())).as("취소 승인 없음").isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, attempt_count, decision_reason, decided_by_member_id, "
            + "decided_at, version, created_at, updated_at) values (18, 105, ?, 'RETURN', 'REJECTED', 0, '검수 불합격', 9, now(), 0, now(), now())", UUID.randomUUID()))
            .as("반품 거절 결정은 직전 실패 코드 없이 받는다(B2 가 쓰고 B1 도메인은 읽기만)").isEqualTo(1);
    }

    @Test
    void returnFaultMigrationRequiresFaultExactlyOnApprovedReturns() {
        // #17 B2c — 기존 반품 행은 귀책 없이 그대로이고, 귀책 없는 승인 · 승인 전 귀책 · 모르는 귀책 값은 막는다
        assertThat(jdbc.queryForObject("select count(*) from orders.claim where id in (?, ?, 16, 19) and return_fault is null", Long.class,
            LEGACY_CLAIM_ID, ROLLING_CLAIM_ID)).isEqualTo(4);
        String approve = "update orders.claim set status = 'APPROVED', payment_id = 77, expected_refund_amount = 900, expected_refund_currency = 'KRW', "
            + "next_attempt_at = now(), approved_at = now(), approved_by_member_id = 9, restock = false, deduction_amount = 0, return_fault = ? where id = 19";
        assertThatThrownBy(() -> jdbc.update(approve, (Object) null)).as("귀책 없는 승인").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(approve, "STORE")).as("모르는 귀책 값").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update orders.claim set return_fault = 'SELLER' where id = 16")).as("승인 전 귀책")
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(approve, "SELLER")).isEqualTo(1);
    }
}
