package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.PaymentSettlementProperties;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * 정산 대사(#219, {@code payment-guide.md} §10)를 켰는데 정산 테이블 · 칼럼이 없으면 기동을 멈춘다 — 운영은 {@code ddl-auto=none} 이라 DDL 을 빠뜨리면
 * 첫 대사 실행에서야 500 으로 드러난다. 꺼져 있으면 DB 를 보지 않는다.
 *
 * <p>모든 싱글턴(JPA 포함)이 만들어진 뒤에 본다 — local · dev 는 {@code ddl-auto=update} 가 테이블을 먼저 만든다. 확인은 엔티티가 쓰는 칼럼을 모두 고르고 행은 읽지 않는
 * {@code where 1 = 0} 질의다 — 테이블만 있고 새 칼럼(예: {@code settlement_day.run_id})이 빠진 경우도 잡는다. 메시지에 테이블 이름만 싣고 DB 오류 원문은 싣지 않는다
 * ({@link PaymentOutboxSchemaGuard} 와 같은 방식).
 */
public class PaymentSettlementSchemaGuard implements SmartInitializingSingleton {

    /** 정산 엔티티가 쓰는 테이블 · 칼럼. 엔티티 칼럼을 바꾸면 여기와 {@code PaymentSettlementSchemaGuardTest} 를 같이 본다. */
    static final List<RequiredTable> REQUIRED_TABLES = List.of(
        new RequiredTable("payment.pg_settlement_item", List.of("id", "transaction_key", "payment_key", "pg_order_id", "sold_date", "paid_out_date", "method",
            "amount", "fee_amount", "pay_out_amount", "currency", "canceled", "approved_at", "collected_at", "created_at", "updated_at")),
        new RequiredTable("payment.settlement_day", List.of("id", "sold_date", "status", "item_count", "pg_amount_total", "fee_total", "pay_out_total",
            "currency", "mismatch_count", "collected_at", "reconciled_at", "run_id", "run_started_at", "created_at", "updated_at", "version")),
        new RequiredTable("payment.settlement_mismatch", List.of("id", "sold_date", "payment_key", "payment_id", "type", "status", "resolution",
            "resolved_by", "resolution_note", "expected_amount", "actual_amount", "currency", "detected_at", "resolved_at", "created_at", "updated_at", "version")),
        new RequiredTable("payment.settlement_mismatch_resolution", List.of("id", "mismatch_id", "resolved_by", "note", "expected_amount", "actual_amount",
            "currency", "resolved_at", "created_at", "updated_at"))
    );

    private final DataSource dataSource;
    private final PaymentSettlementProperties properties;

    public PaymentSettlementSchemaGuard(DataSource dataSource, PaymentSettlementProperties properties) {
        this.dataSource = dataSource;
        this.properties = properties;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!properties.enabled()) {
            return;
        }
        List<String> missing = missingTables();
        if (!missing.isEmpty()) {
            throw new IllegalStateException("정산 대사(payment.settlement.enabled)가 켜져 있는데 정산 테이블 또는 칼럼이 없습니다: " + String.join(", ", missing)
                + " — 운영 DDL(payment-schema.sql 의 pg_settlement_item · settlement_day · settlement_mismatch · settlement_mismatch_resolution)을 먼저 적용하세요 "
                + "(coding-conventions.md §9-8)");
        }
    }

    private List<String> missingTables() {
        List<String> missing = new ArrayList<>();
        try (Connection connection = dataSource.getConnection()) {
            for (RequiredTable table : REQUIRED_TABLES) {
                if (!readable(connection, table)) {
                    missing.add(table.name());
                }
            }
        } catch (SQLException exception) {
            // 연결 자체가 안 되면 여기서 판정하지 않는다 — DataSource · JPA 가 이미 기동을 멈췄거나 따로 드러난다
            throw new IllegalStateException("정산 테이블을 확인하지 못했습니다. cause=" + exception.getClass().getSimpleName());
        }
        return missing;
    }

    private static boolean readable(Connection connection, RequiredTable table) throws SQLException {
        // 테이블 · 칼럼 이름은 위 상수뿐이다 — 외부 입력이 들어오지 않는다
        try (Statement statement = connection.createStatement()) {
            statement.execute("select " + String.join(", ", table.columns()) + " from " + table.name() + " where 1 = 0");
            return true;
        } catch (SQLException exception) {
            if (!connection.getAutoCommit()) {
                // PostgreSQL 은 실패한 문장 뒤 트랜잭션을 중단한다 — 다음 테이블 확인이 같은 이유로 실패하지 않게 되돌린다
                connection.rollback();
            }
            return false;
        }
    }

    /** 확인할 테이블(스키마 포함)과 칼럼. */
    record RequiredTable(String name, List<String> columns) {
    }
}
