package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportExecutionGate;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * 공헌이익 리포트 접수를 켰는데 증거 테이블이나 칼럼이 없거나 확인할 수 없으면 기동을 멈춘다. 운영은 {@code ddl-auto=none}이라 DDL을 빠뜨려도 첫 작업이 실패할 때까지
 * 드러나지 않는다. 꺼져 있으면 DB를 보지 않는다.
 *
 * <p>JPA를 포함한 모든 싱글턴이 만들어진 뒤에 행을 읽지 않는 질의로 확인한다. 메시지에는 테이블 이름과 SQLState만 싣고 DB 오류 원문은 싣지 않는다.
 */
public class ContributionMarginReportSchemaGuard implements SmartInitializingSingleton {

    static final String TABLE = "operations.contribution_margin_cohort_evidence";
    /** 증거 엔티티가 쓰는 칼럼. 엔티티를 바꾸면 함께 바꾼다. */
    static final List<String> COLUMNS = List.of("id", "job_id", "job_type", "period_from", "period_to", "currency", "request_version", "format_version",
        "approval_count", "order_read_started_at", "pinned_attempt", "body_bytes", "body_sha256", "body_json", "created_at", "updated_at");

    /** PostgreSQL의 undefined_table·undefined_column과 H2의 대응값. */
    private static final Set<String> MISSING_STATES = Set.of("42P01", "42703", "42S02", "42S22");
    private static final int QUERY_TIMEOUT_SECONDS = 5;

    private final DataSource dataSource;
    private final ContributionMarginReportExecutionGate gate;

    public ContributionMarginReportSchemaGuard(DataSource dataSource, ContributionMarginReportExecutionGate gate) {
        this.dataSource = dataSource;
        this.gate = gate;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!gate.enabled()) {
            return;
        }
        // 테이블과 칼럼 이름은 위 상수뿐이다. 외부 입력이 들어오지 않는다.
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            statement.execute("select " + String.join(", ", COLUMNS) + " from " + TABLE + " where 1 = 0");
        } catch (SQLException exception) {
            throw stop(exception);
        }
    }

    /** 스키마 누락과 권한·연결·시간 초과는 조치가 다르므로 문구를 나눈다. */
    private static IllegalStateException stop(SQLException exception) {
        String state = exception.getSQLState();
        String reason = state != null && MISSING_STATES.contains(state)
            ? "테이블 또는 칼럼이 없습니다: " + TABLE + " — 운영 DDL을 먼저 적용하세요 (contribution-margin.md)"
            : "증거 테이블을 확인하지 못했습니다: " + TABLE;
        return new IllegalStateException("공헌이익 리포트 접수(operations.contribution-margin.report.execution-enabled)가 켜져 있는데 " + reason
            + " [SQLState=" + state + "]");
    }
}
