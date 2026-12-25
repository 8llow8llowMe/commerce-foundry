package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.contributionmargin.adapter.out.persistence.entity.ContributionMarginCohortEvidenceEntity;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportExecutionGate;
import jakarta.persistence.Column;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ContributionMarginReportSchemaGuardTest {

    private static final AtomicInteger DATABASES = new AtomicInteger();

    @Test
    @DisplayName("켜져 있고 증거 테이블과 칼럼이 모두 있으면 기동한다")
    void passesWhenTheTableExists() {
        assertThatCode(() -> check(true, database(ContributionMarginReportSchemaGuard.COLUMNS))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("켜져 있는데 테이블이 없으면 테이블 이름과 SQLState만 알리고 기동을 멈춘다")
    void stopsWhenTheTableIsMissing() {
        assertMissing(database(List.of()), "42S02");
    }

    @Test
    @DisplayName("칼럼 하나가 빠져도 기동을 멈춘다")
    void stopsWhenAColumnIsMissing() {
        assertMissing(database(ContributionMarginReportSchemaGuard.COLUMNS.stream().filter(column -> !column.equals("body_sha256")).toList()), "42S22");
    }

    @Test
    @DisplayName("DB에 연결하지 못하면 오류 원문 없이 기동을 멈춘다")
    void hidesTheConnectionFailure() throws SQLException {
        var dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("synthetic-connection-detail", "08001"));

        assertUnverified(dataSource, "08001");
    }

    @Test
    @DisplayName("권한이 없으면 누락으로 단정하지 않고 확인하지 못했다고 알리며, 질의에는 시간 상한이 있다")
    void separatesOtherFailuresFromAMissingSchema() throws SQLException {
        var dataSource = mock(DataSource.class, RETURNS_DEEP_STUBS);
        var statement = dataSource.getConnection().createStatement();
        when(statement.execute(anyString())).thenThrow(new SQLException("synthetic-connection-detail", "42501"));

        assertUnverified(dataSource, "42501");

        verify(statement).setQueryTimeout(5);
    }

    @ParameterizedTest
    @ValueSource(strings = {"42P01", "42703"})
    @DisplayName("PostgreSQL의 테이블·칼럼 누락 코드를 누락으로 알린다")
    void recognizesThePostgresCodes(String state) throws SQLException {
        var dataSource = mock(DataSource.class, RETURNS_DEEP_STUBS);
        var statement = dataSource.getConnection().createStatement();
        when(statement.execute(anyString())).thenThrow(new SQLException("synthetic", state));

        assertMissing(dataSource, state);
    }

    @Test
    @DisplayName("꺼져 있으면 DB를 보지 않는다")
    void neverTouchesTheDatabaseWhenOff() {
        var dataSource = mock(DataSource.class);
        check(false, dataSource);
        verifyNoInteractions(dataSource);
    }

    @Test
    @DisplayName("확인하는 칼럼은 증거 엔티티의 칼럼과 같다")
    void checksEveryEntityColumn() {
        var mapped = Stream.<Class<?>>iterate(ContributionMarginCohortEvidenceEntity.class, type -> type != Object.class, Class::getSuperclass)
            .flatMap(type -> Arrays.stream(type.getDeclaredFields())).map(field -> field.getAnnotation(Column.class))
            .filter(column -> column != null).map(Column::name).toList();

        assertThat(ContributionMarginReportSchemaGuard.COLUMNS).containsExactlyInAnyOrderElementsOf(mapped);
    }

    private static void assertMissing(DataSource dataSource, String state) {
        assertThatThrownBy(() -> check(true, dataSource)).isInstanceOf(IllegalStateException.class).hasNoCause()
            .hasMessageContaining("테이블 또는 칼럼이 없습니다: operations.contribution_margin_cohort_evidence —").hasMessageContaining("SQLState=" + state);
    }

    private static void assertUnverified(DataSource dataSource, String state) {
        assertThatThrownBy(() -> check(true, dataSource)).isInstanceOf(IllegalStateException.class).hasNoCause()
            .hasMessageContaining("확인하지 못했습니다: operations.contribution_margin_cohort_evidence").hasMessageContaining("SQLState=" + state)
            .hasMessageNotContaining("없습니다").hasMessageNotContaining("synthetic-connection-detail");
    }

    private static void check(boolean enabled, DataSource dataSource) {
        new ContributionMarginReportSchemaGuard(dataSource, new ContributionMarginReportExecutionGate(enabled)).afterSingletonsInstantiated();
    }

    private static DataSource database(List<String> columns) {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:margin-guard-" + DATABASES.incrementAndGet()
            + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations", "sa", "");
        var jdbc = new JdbcTemplate(dataSource);
        // H2는 테이블이 하나도 없는 DB에서 다른 SQLState를 낸다.
        jdbc.execute("create table operations.synthetic_other (id bigint)");
        if (!columns.isEmpty()) {
            jdbc.execute("create table " + ContributionMarginReportSchemaGuard.TABLE
                + columns.stream().map(column -> column + " varchar(10)").collect(Collectors.joining(", ", " (", ")")));
        }
        return dataSource;
    }
}
