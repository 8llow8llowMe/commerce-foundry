package com.commercefoundry.domainlayer.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 같은 테스트 JVM의 결제 관측 슬라이스에서 공유한다. Testcontainers가 JVM 종료 시 컨테이너를 정리한다. */
public final class PaymentObservationTestPostgres {

    public static final String RESOURCE_LOCK = "payment-observation-test-postgres";

    private static final List<String> TABLES = List.of("payment.payment", "payment.payment_auto_cancel");
    private static final PostgreSQLContainer INSTANCE = start();

    private PaymentObservationTestPostgres() {
    }

    public static PostgreSQLContainer instance() {
        return INSTANCE;
    }

    public static void assertEmpty(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        for (String table : TABLES) {
            assertThat(jdbc.queryForObject("select count(*) from " + table, Long.class))
                .as("Committed rows in %s", table)
                .isZero();
        }
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/payment-schema.sql");
        postgres.start();
        return postgres;
    }
}
