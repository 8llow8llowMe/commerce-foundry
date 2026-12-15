package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.ProductCatalogRepositoryTestPostgres;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Production engine and schema execute the inherited CAS and transaction contracts. */
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(ProductCatalogRepositoryTestPostgres.RESOURCE_LOCK)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate"})
class ProductOptionsUpdatePostgresIntegrationTest extends ProductOptionsUpdateIntegrationTest {
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = ProductCatalogRepositoryTestPostgres.container();

    @Autowired DataSource dataSource;

    @Autowired JdbcTemplate jdbc;

    @BeforeAll
    @AfterAll
    static void verifySharedDatabase(@Autowired JdbcTemplate jdbc) {
        ProductEditPostgresAssertions.assertCleanDatabase(jdbc);
    }

    @AfterEach
    void cleanPrices() {
        tx.executeWithoutResult(status -> {
            // 상위 테스트가 SKU를 지우기 전에 생성된 SKU의 가격 행까지 제거한다.
            jdbc.update("""
                delete from product.sku_price
                where sku_id in (select id from product.sku where product_id = ?)
                """, ID);
            jdbc.update("delete from product.product_price where product_id = ?", ID);
        });
    }

    @Test
    void generatedUpgradePreservesLegacyRowsAndInitializesTranslationsToNull() throws Exception {
        // PostgreSQL transactional DDL isolates this legacy upgrade exercise from the application schema and inherited tests.
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                var groupsBefore = legacyRows(connection, "product_option_group");
                var valuesBefore = legacyRows(connection, "product_option_value");
                try (var statement = connection.createStatement()) {
                    statement.execute("alter table product.product_option_group drop column name_en");
                    statement.execute("alter table product.product_option_value drop column name_en");
                }
                ScriptUtils.executeSqlScript(connection,
                    new EncodedResource(new ClassPathResource("ddl/option-localization-upgrade.sql"), java.nio.charset.StandardCharsets.UTF_8));
                assertThat(legacyRows(connection, "product_option_group")).isEqualTo(groupsBefore);
                assertThat(legacyRows(connection, "product_option_value")).isEqualTo(valuesBefore);
                for (String table : List.of("product_option_group", "product_option_value")) {
                    try (var statement = connection.createStatement();
                         var rows = statement.executeQuery("select name_en from product." + table)) {
                        int count = 0;
                        while (rows.next()) {
                            assertThat(rows.getString(1)).isNull();
                            count++;
                        }
                        assertThat(count).isPositive();
                    }
                }
            } finally {
                connection.rollback();
            }
        }
        ProductEditPostgresAssertions.assertOriginalOptionColumns(jdbc);
    }

    private static List<List<Object>> legacyRows(Connection connection, String table) throws SQLException {
        var result = new ArrayList<List<Object>>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("select * from product." + table + " order by id")) {
            var metadata = rows.getMetaData();
            while (rows.next()) {
                var row = new ArrayList<Object>();
                for (int column = 1; column <= metadata.getColumnCount(); column++) {
                    if (!metadata.getColumnName(column).equals("name_en")) row.add(rows.getObject(column));
                }
                result.add(row);
            }
        }
        return result;
    }
}

final class ProductEditPostgresAssertions {

    private ProductEditPostgresAssertions() {
    }

    static void assertCleanDatabase(JdbcTemplate jdbc) {
        ProductCatalogRepositoryTestPostgres.assertFixturesRolledBack(jdbc);
        // 스냅숏은 이 테이블들을 비워 둔다. 생성된 ID의 행과 고아 행도 검사한다.
        for (String table : List.of("product", "product_category", "product_image", "product_content_block", "product_content_block_image",
            "product_option_group", "product_option_value", "sku", "stock", "stock_adjustment_history",
            "stock_reservation", "stock_reservation_item", "sku_cost", "product_price", "sku_price")) {
            assertThat(jdbc.queryForObject("select count(*) from product." + table, Long.class))
                .as("committed rows in product.%s", table)
                .isZero();
        }
        assertOriginalOptionColumns(jdbc);
    }

    static void assertOriginalOptionColumns(JdbcTemplate jdbc) {
        var columns = jdbc.query("""
            select table_name, ordinal_position, data_type, character_maximum_length, is_nullable, column_default
            from information_schema.columns
            where table_schema = 'product' and table_name in ('product_option_group', 'product_option_value') and column_name = 'name_en'
            """, (row, index) -> tuple(row.getString("table_name"), row.getInt("ordinal_position"), row.getString("data_type"),
                row.getInt("character_maximum_length"), row.getString("is_nullable"), row.getString("column_default")));
        assertThat(columns)
            .as("original name_en columns")
            .containsExactlyInAnyOrder(
                tuple("product_option_group", 6, "character varying", 30, "YES", null),
                tuple("product_option_value", 6, "character varying", 50, "YES", null));
    }
}
