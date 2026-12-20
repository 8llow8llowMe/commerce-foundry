package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.VisitAnalyticsTestPostgres;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Locale;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "visit-analytics.enabled=false", "visit-analytics.country-read.enabled=true"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(VisitAnalyticsTestPostgres.RESOURCE_LOCK)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class VisitCountryAdminReadPostgresTest {

    private static final String ANALYTICS = "/api/v1/admin/analytics";
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final String UNAVAILABLE = "VISIT_ANALYTICS_004";

    @ServiceConnection
    private static final PostgreSQLContainer POSTGRES = VisitAnalyticsTestPostgres.instance();

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;

    @BeforeAll
    @AfterAll
    static void verifySharedDatabaseIsEmpty(@Autowired JdbcTemplate jdbc) {
        VisitAnalyticsTestPostgres.assertEmpty(jdbc);
    }

    @AfterEach
    void cleanCommittedFixtures() {
        VisitAnalyticsTestPostgres.cleanCommittedFixtures(jdbc);
    }

    @Test
    void readsBothKoreanDatesAndKeepsTheCountryTotalSeparateFromAllVisits() throws Exception {
        LocalDate from = TODAY.minusDays(2);
        country(from.minusDays(1), "KR", 400);
        country(from, "KR", 25);
        country(TODAY, "KR", 10);
        country(TODAY, "JP", 35);
        country(TODAY, "US", 10);
        country(TODAY, "CA", 0);
        country(from, "", 60);
        country(TODAY, "", 20);
        country(TODAY.plusDays(1), "", 500);
        jdbc.update("""
            insert into operations.visit_page_daily (visit_day, page, view_count, landing_count)
            values (?, 'HOME', 280, 185)
            """, from);
        try {
            mvc.perform(read("/summary", from, TODAY).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dataBody.visits").value(185));

            countries(from, TODAY, MemberRole.OWNER)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.dataBody.totalVisits").value(160))
                .andExpect(jsonPath("$.dataBody.rows.length()").value(4))
                .andExpect(jsonPath("$.dataBody.rows[0].countryCode").value("JP"))
                .andExpect(jsonPath("$.dataBody.rows[0].visits").value(35))
                .andExpect(jsonPath("$.dataBody.rows[1].countryCode").value("KR"))
                .andExpect(jsonPath("$.dataBody.rows[1].visits").value(35))
                .andExpect(jsonPath("$.dataBody.rows[2].countryCode").value("US"))
                .andExpect(jsonPath("$.dataBody.rows[2].visits").value(10))
                .andExpect(jsonPath("$.dataBody.rows[3].countryCode").value(nullValue()))
                .andExpect(jsonPath("$.dataBody.rows[3].visits").value(80));
        } finally {
            jdbc.update("delete from operations.visit_page_daily where visit_day = ? and page = 'HOME'", from);
        }
    }

    @Test
    void readsSeoulMonthEndAndStartSeparatelyAndCombinesBothDates() throws Exception {
        LocalDate monthEnd = LocalDate.of(2026, 11, 30);
        LocalDate monthStart = monthEnd.plusDays(1);
        country(monthEnd.minusDays(1), "KR", 400);
        country(monthEnd, "KR", 12);
        country(monthEnd, "", 3);
        country(monthStart, "KR", 7);
        country(monthStart, "JP", 9);
        country(monthStart, "", 5);
        country(monthStart.plusDays(1), "JP", 500);
        jdbc.update("""
            insert into operations.visit_page_daily (visit_day, page, view_count, landing_count)
            values (?, 'HOME', 61, 40), (?, 'HOME', 55, 35)
            """, monthEnd, monthStart);

        countries(monthEnd, monthEnd, MemberRole.ADMIN)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.totalVisits").value(15))
            .andExpect(jsonPath("$.dataBody.rows.length()").value(2))
            .andExpect(jsonPath("$.dataBody.rows[0].countryCode").value("KR"))
            .andExpect(jsonPath("$.dataBody.rows[0].visits").value(12))
            .andExpect(jsonPath("$.dataBody.rows[1].countryCode").value(nullValue()))
            .andExpect(jsonPath("$.dataBody.rows[1].visits").value(3));

        countries(monthStart, monthStart, MemberRole.ADMIN)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.totalVisits").value(21))
            .andExpect(jsonPath("$.dataBody.rows.length()").value(3))
            .andExpect(jsonPath("$.dataBody.rows[0].countryCode").value("JP"))
            .andExpect(jsonPath("$.dataBody.rows[0].visits").value(9))
            .andExpect(jsonPath("$.dataBody.rows[1].countryCode").value("KR"))
            .andExpect(jsonPath("$.dataBody.rows[1].visits").value(7))
            .andExpect(jsonPath("$.dataBody.rows[2].countryCode").value(nullValue()))
            .andExpect(jsonPath("$.dataBody.rows[2].visits").value(5));

        countries(monthEnd, monthStart, MemberRole.ADMIN)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.totalVisits").value(36))
            .andExpect(jsonPath("$.dataBody.rows.length()").value(3))
            .andExpect(jsonPath("$.dataBody.rows[0].countryCode").value("KR"))
            .andExpect(jsonPath("$.dataBody.rows[0].visits").value(19))
            .andExpect(jsonPath("$.dataBody.rows[1].countryCode").value("JP"))
            .andExpect(jsonPath("$.dataBody.rows[1].visits").value(9))
            .andExpect(jsonPath("$.dataBody.rows[2].countryCode").value(nullValue()))
            .andExpect(jsonPath("$.dataBody.rows[2].visits").value(8));

        mvc.perform(read("/summary", monthEnd, monthStart).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.visits").value(75));
    }

    @Test
    void returnsEveryStoredCountryAndDistinguishesUnknownFromEmpty() throws Exception {
        countries(TODAY, TODAY, MemberRole.ADMIN)
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.dataBody.totalVisits").value(0))
            .andExpect(jsonPath("$.dataBody.rows").isEmpty());

        country(TODAY, "", 2);
        countries(TODAY, TODAY, MemberRole.ADMIN)
            .andExpect(jsonPath("$.dataBody.totalVisits").value(2))
            .andExpect(jsonPath("$.dataBody.rows[0].countryCode").value(nullValue()));

        Arrays.stream(Locale.getISOCountries()).sorted().limit(21).forEach(code -> country(TODAY, code, 1));
        countries(TODAY, TODAY, MemberRole.ADMIN)
            .andExpect(jsonPath("$.dataBody.totalVisits").value(23))
            .andExpect(jsonPath("$.dataBody.rows.length()").value(22))
            .andExpect(jsonPath("$.dataBody.rows[21].countryCode").value(nullValue()));
    }

    @Test
    void requiresTheExistingReportRolesAndValidKoreanDateRange() throws Exception {
        mvc.perform(read("/countries", TODAY, TODAY)).andExpect(status().isUnauthorized())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        for (var role : new MemberRole[]{MemberRole.CUSTOMER, MemberRole.STAFF, MemberRole.MANAGER}) {
            countries(TODAY, TODAY, role)
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.dataHeader.resultCode").value("SECURITY_005"));
        }
        country(TODAY, "KR", 2);
        country(TODAY.minusDays(399), "JP", 3);
        countries(TODAY.minusDays(30), TODAY, MemberRole.ADMIN)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.totalVisits").value(2));
        countries(TODAY.minusDays(399), TODAY.minusDays(399), MemberRole.OWNER)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.totalVisits").value(3));
        assertInvalidPeriod(countries(TODAY.minusDays(31), TODAY, MemberRole.ADMIN));
        assertInvalidPeriod(countries(TODAY.minusDays(400), TODAY.minusDays(400), MemberRole.ADMIN));
        assertInvalidPeriod(countries(TODAY, TODAY.plusDays(1), MemberRole.ADMIN));
        assertInvalidPeriod(mvc.perform(get(ANALYTICS + "/countries").param("from", "2026-02-30")
            .param("to", TODAY.toString()).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN))));
        assertInvalidPeriod(mvc.perform(get(ANALYTICS + "/countries")
            .header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN))));
    }

    @Test
    void enforcesStorageConstraintsAndRejectsUnknownIsoCodesWithoutExposingThem() throws Exception {
        country(TODAY, "", 1);
        assertThatThrownBy(() -> country(TODAY, "", 2)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> country(TODAY, "kr", 2)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> country(TODAY, "KR", -1)).isInstanceOf(DataIntegrityViolationException.class);
        country(TODAY, "ZZ", 2);
        assertUnavailable(countries(TODAY, TODAY, MemberRole.ADMIN));
    }

    @Test
    void returnsAServiceErrorWhenTheRealPostgresReadFails() throws Exception {
        jdbc.execute("alter table operations.visit_country_daily rename to visit_country_daily_unavailable");
        try {
            assertUnavailable(countries(TODAY, TODAY, MemberRole.ADMIN));
        } finally {
            jdbc.execute("alter table operations.visit_country_daily_unavailable rename to visit_country_daily");
        }
        countries(TODAY, TODAY, MemberRole.ADMIN).andExpect(status().isOk());
    }

    @Test
    void returnsAServiceErrorWhenPostgresLocksTheReadPastItsDeadline() throws Exception {
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute("set local idle_in_transaction_session_timeout = '15s'");
                statement.execute("lock table operations.visit_country_daily in access exclusive mode");
                assertUnavailable(countries(TODAY, TODAY, MemberRole.ADMIN));
            } finally {
                connection.rollback();
            }
        }
        countries(TODAY, TODAY, MemberRole.ADMIN).andExpect(status().isOk());
    }

    private void country(LocalDate day, String countryCode, long count) {
        jdbc.update("""
            insert into operations.visit_country_daily (visit_day, country_code, landing_count)
            values (?, ?, ?)
            """, day, countryCode, count);
    }

    private ResultActions countries(LocalDate from, LocalDate to, MemberRole role) throws Exception {
        return mvc.perform(read("/countries", from, to).header(HttpHeaders.AUTHORIZATION, bearer(role)));
    }

    private static MockHttpServletRequestBuilder read(String path, LocalDate from, LocalDate to) {
        return get(ANALYTICS + path).param("from", from.toString()).param("to", to.toString());
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private static void assertInvalidPeriod(ResultActions response) throws Exception {
        response.andExpect(status().isBadRequest())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.dataHeader.resultCode").value("VISIT_ANALYTICS_101"));
    }

    private static void assertUnavailable(ResultActions response) throws Exception {
        response.andExpect(status().isServiceUnavailable())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.dataHeader.resultCode").value(UNAVAILABLE))
            .andExpect(jsonPath("$.dataBody").value(nullValue()));
    }

    @TestConfiguration
    static class SeoulMidnightClock {
        @Bean
        @Primary
        Clock visitCountryClock() {
            return Clock.fixed(Instant.parse("2026-12-06T15:00:00Z"), ZoneOffset.UTC);
        }
    }
}
