package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.global.config.PaymentSettlementSchemaGuard.RequiredTable;
import com.commercefoundry.global.properties.PaymentSettlementProperties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 정산 테이블 기동 가드 (#219) — 정산 대사를 켰으면 {@code pg_settlement_item} · {@code settlement_day} · {@code settlement_mismatch} ·
 * {@code settlement_mismatch_resolution}(PR3b) 와 엔티티 칼럼이 없을 때 기동을 멈춘다.
 * H2(PostgreSQL 모드) 인메모리 DB 로 본다 ({@code PaymentOutboxSchemaGuardTest} 선례).
 */
class PaymentSettlementSchemaGuardTest {

    private static final AtomicInteger DATABASES = new AtomicInteger();

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(GuardTestConfig.class);

    @Test
    @DisplayName("켜져 있고 네 테이블 · 칼럼이 모두 있으면 기동한다")
    void startsWhenSchemaExists() {
        runner.withPropertyValues("payment.settlement.enabled=true")
            .run(context -> assertThat(context).hasNotFailed().hasSingleBean(PaymentSettlementSchemaGuard.class));
    }

    @Test
    @DisplayName("켜져 있는데 테이블이 없으면 기동을 멈추고 빠진 테이블 이름만 알린다")
    void failsWhenTableMissing() {
        runner.withPropertyValues("payment.settlement.enabled=true", "test.omit-table=payment.settlement_mismatch")
            .run(context -> assertThat(context).hasFailed().getFailure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("없습니다: payment.settlement_mismatch —"));
        runner.withPropertyValues("payment.settlement.enabled=true", "test.create=false")
            .run(context -> assertThat(context).hasFailed().getFailure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("없습니다: payment.pg_settlement_item, payment.settlement_day, payment.settlement_mismatch, "
                    + "payment.settlement_mismatch_resolution —"));
        runner.withPropertyValues("payment.settlement.enabled=true", "test.omit-table=payment.settlement_mismatch_resolution")
            .run(context -> assertThat(context).hasFailed().getFailure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("없습니다: payment.settlement_mismatch_resolution —"));
    }

    @Test
    @DisplayName("PR3b 이전 스키마(settlement_mismatch 에 resolved_by · resolution_note 없음)면 기동을 멈춘다 — 운영 DDL 을 먼저 적용하라는 뜻이다")
    void failsWhenResolutionColumnsMissing() {
        runner.withPropertyValues("payment.settlement.enabled=true", "test.omit-column=payment.settlement_mismatch.resolved_by")
            .run(context -> assertThat(context).hasFailed().getFailure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("없습니다: payment.settlement_mismatch —"));
        runner.withPropertyValues("payment.settlement.enabled=true", "test.omit-column=payment.settlement_mismatch.resolution_note")
            .run(context -> assertThat(context).hasFailed().getFailure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("없습니다: payment.settlement_mismatch —"));
    }

    @Test
    @DisplayName("켜져 있는데 테이블은 있고 새 칼럼(settlement_day.run_id)이 빠졌으면 기동을 멈춘다")
    void failsWhenColumnMissing() {
        runner.withPropertyValues("payment.settlement.enabled=true", "test.omit-column=payment.settlement_day.run_id")
            .run(context -> assertThat(context).hasFailed().getFailure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("없습니다: payment.settlement_day —"));
    }

    @Test
    @DisplayName("꺼져 있으면 테이블이 없어도 기동한다 — DB 를 보지 않는다")
    void disabledSkipsCheck() {
        runner.withPropertyValues("payment.settlement.enabled=false", "test.create=false")
            .run(context -> assertThat(context).hasNotFailed());
        runner.withPropertyValues("test.create=false")
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(PaymentSettlementProperties.class)
    static class GuardTestConfig {

        /** 테스트마다 새 DB — 가드의 테이블 · 칼럼 목록으로 만들되 {@code test.omit-table} · {@code test.omit-column} 은 뺀다. */
        @Bean
        DataSource dataSource(Environment environment) {
            DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:payment-settlement-guard-" + DATABASES.incrementAndGet() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS payment",
                "sa", "");
            if (!environment.getProperty("test.create", Boolean.class, true)) {
                return dataSource;
            }
            String omitTable = environment.getProperty("test.omit-table", "");
            String omitColumn = environment.getProperty("test.omit-column", "");
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            for (RequiredTable table : PaymentSettlementSchemaGuard.REQUIRED_TABLES) {
                if (table.name().equals(omitTable)) {
                    continue;
                }
                String columns = table.columns().stream()
                    .filter(column -> !(table.name() + "." + column).equals(omitColumn))
                    .map(column -> column + " varchar(10)")
                    .collect(Collectors.joining(", "));
                jdbc.execute("create table " + table.name() + " (" + columns + ")");
            }
            return dataSource;
        }

        @Bean
        PaymentSettlementSchemaGuard paymentSettlementSchemaGuard(DataSource dataSource, PaymentSettlementProperties properties) {
            return new PaymentSettlementSchemaGuard(dataSource, properties);
        }
    }
}
