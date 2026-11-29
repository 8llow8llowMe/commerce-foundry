package com.commercefoundry.security.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

/** 운영자 권한 거부 감사 (#236) — 줄 모양 · 대상 축약 · 창 억제 · 키 상한 · 설정 범위. */
class AdminAccessDeniedAuditTest {

    private static final Instant NOW = Instant.parse("2026-11-29T03:00:00Z");
    private final MutableClock clock = new MutableClock(NOW);
    private final Logger audit = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
    private final Logger diagnostics = (Logger) LoggerFactory.getLogger(AdminAccessDeniedAudit.class);
    private final ListAppender<ILoggingEvent> auditLines = new ListAppender<>();
    private final ListAppender<ILoggingEvent> diagnosticLines = new ListAppender<>();

    @BeforeEach
    void attach() {
        auditLines.start();
        diagnosticLines.start();
        audit.addAppender(auditLines);
        diagnostics.addAppender(diagnosticLines);
    }

    @AfterEach
    void detach() {
        audit.detachAppender(auditLines);
        diagnostics.detachAppender(diagnosticLines);
    }

    private List<String> lines() {
        return auditLines.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    @DisplayName("운영자 403 은 admin.audit 한 줄 — 메서드와 어드민 바로 아래 자원 이름만 남고 식별자 · 하위 경로는 남지 않는다")
    void writesOneLineWithMethodAndResourceOnly() {
        new AdminAccessDeniedAudit(clock, Duration.ofMinutes(1), 10).deny(42, "PATCH", "/api/v1/admin/claims/4611686018427387904/refund");

        assertThat(lines()).containsExactly(
            "action=ADMIN_ACCESS_DENIED actorMemberId=42 target=admin-api?method=PATCH&resource=claims result=FAILURE");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "GET    | /api/v1/admin/settlements          | admin-api?method=GET&resource=settlements",
        "GET    | /api/v1/admin/staff;jsessionid=x   | admin-api?method=GET&resource=staff",
        "GET    | /api/v1/admin/Products/1           | admin-api?method=GET&resource=unknown",
        "GET    | /api/v1/admin/a%40b.com            | admin-api?method=GET&resource=unknown",
        "GET    | /api/v1/admin/                     | admin-api?method=GET&resource=unknown",
        "DELETE | /api/v1/orders/1                   | admin-api?method=DELETE&resource=non-admin",
        "get    | /api/v1/admin/claims               | admin-api?method=OTHER&resource=claims"
    })
    @DisplayName("자원 이름은 [a-z0-9-] 한 구간만 — 그 밖은 unknown · non-admin, 메서드가 대문자가 아니면 OTHER")
    void targetKeepsOnlySafeTokens(String method, String path, String expected) {
        assertThat(AdminAccessDeniedAudit.target(method, path)).isEqualTo(expected);
    }

    @Test
    @DisplayName("같은 행위자 · 메서드 · 자원은 창에 한 줄 — 창이 지나면 다시 남고, 다른 자원 · 행위자는 따로 센다")
    void suppressesSameKeyWithinWindow() {
        var audit = new AdminAccessDeniedAudit(clock, Duration.ofMinutes(1), 10);
        audit.deny(42, "GET", "/api/v1/admin/settlements");
        clock.advance(Duration.ofSeconds(59));
        audit.deny(42, "GET", "/api/v1/admin/settlements/7");
        audit.deny(42, "GET", "/api/v1/admin/staff");
        audit.deny(43, "GET", "/api/v1/admin/settlements");
        clock.advance(Duration.ofSeconds(1));
        audit.deny(42, "GET", "/api/v1/admin/settlements");

        assertThat(lines()).hasSize(4);
    }

    @Test
    @DisplayName("키 상한이 차면 지난 키를 비우고, 그래도 차 있으면 새 키는 남기지 않고 억제 WARN 을 창에 한 번만 남긴다")
    void boundedKeysSuppressNewKeysWithOneWarningPerWindow() {
        var audit = new AdminAccessDeniedAudit(clock, Duration.ofMinutes(1), 2);
        audit.deny(1, "GET", "/api/v1/admin/a");
        audit.deny(2, "GET", "/api/v1/admin/a");
        audit.deny(3, "GET", "/api/v1/admin/a");
        audit.deny(4, "GET", "/api/v1/admin/a");

        assertThat(lines()).hasSize(2);
        assertThat(diagnosticLines.list).extracting(ILoggingEvent::getFormattedMessage)
            .containsExactly("admin access denied audit suppressed. suppressedTotal=1, maxKeys=2");

        clock.advance(Duration.ofMinutes(1)); // 앞 키가 만료돼 비워진다
        audit.deny(3, "GET", "/api/v1/admin/a");
        assertThat(lines()).hasSize(3);
    }

    @Test
    @DisplayName("설정은 기본 1분 · 1,000 키이고 범위 밖이면 기동을 멈춘다")
    void readsBoundedSettings() {
        assertThat(AdminAccessDeniedAudit.fromEnvironment(new MockEnvironment())).isNotNull();
        assertThat(AdminAccessDeniedAudit.fromEnvironment(new MockEnvironment()
            .withProperty(AdminAccessDeniedAudit.WINDOW_PROPERTY, "30s").withProperty(AdminAccessDeniedAudit.MAX_KEYS_PROPERTY, "5"))).isNotNull();
        assertThatThrownBy(() -> AdminAccessDeniedAudit.fromEnvironment(new MockEnvironment().withProperty(AdminAccessDeniedAudit.WINDOW_PROPERTY, "2h")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AdminAccessDeniedAudit.fromEnvironment(new MockEnvironment().withProperty(AdminAccessDeniedAudit.MAX_KEYS_PROPERTY, "0")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
