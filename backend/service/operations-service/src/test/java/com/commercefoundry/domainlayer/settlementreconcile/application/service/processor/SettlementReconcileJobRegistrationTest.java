package com.commercefoundry.domainlayer.settlementreconcile.application.service.processor;

import static com.commercefoundry.domainlayer.job.support.JobFixtures.handler;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.handlers;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.SettlementReconcileGatewayPort;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.json.JsonMapper;

/**
 * 정산 대사 핸들러가 작업 엔진의 기동 검증({@code JobHandlerProcessor} — 종류 형식 · READ 권한 · lease 는 heartbeat 의 3배 이상 · 종류별 동시 상한)을 통과하고,
 * 엔진 기본값이 채워진 옵션이 의도한 값인지 본다. 리스 연장 동작 자체는 {@code JobWorkerFacadeTest#heartbeatWritesProgress} 가 본다.
 */
class SettlementReconcileJobRegistrationTest {

    private static final Duration FEIGN_READ_TIMEOUT = Duration.ofMinutes(15);

    private final SettlementReconcileJobProcessor settlementHandler = new SettlementReconcileJobProcessor(
        mock(SettlementReconcileGatewayPort.class), mock(ApplicationEventPublisher.class), Clock.systemUTC(), JsonMapper.builder().build(), true);

    @Test
    @DisplayName("기동 검증을 통과하고, 비운 칸은 엔진 기본값(리스 5분)으로 채워진다 — 실행 상한 2시간 · 시도 3회 · 인스턴스당 동시 1건")
    void passesEngineValidationWithIntendedOptions() {
        JobHandlerProcessor registry = new JobHandlerProcessor(handlers(handler("REPORT_EXPORT"), settlementHandler), properties());

        var registered = registry.find("SETTLEMENT_RECONCILE").orElseThrow();

        assertThat(registered.permission()).isEqualTo(AdminPermission.SETTLEMENT_READ);
        assertThat(registered.options()).isEqualTo(new JobHandlerOptions(Duration.ofMinutes(5), 3, Duration.ofHours(2), 1));
        assertThat(registry.readableTypes(Set.of(AdminPermission.SETTLEMENT_READ))).containsExactly("SETTLEMENT_RECONCILE");
        assertThat(registry.readableTypes(Set.of(AdminPermission.REPORT_READ))).doesNotContain("SETTLEMENT_RECONCILE");
    }

    @Test
    @DisplayName("한 시도의 상한(2시간)은 7일 × 호출 한 번 최악(Feign read timeout 15분) 보다 길다")
    void maxRunDurationCoversWorstCase() {
        Duration worstCase = FEIGN_READ_TIMEOUT.multipliedBy(SettlementReconcileJobProcessor.DAYS);

        assertThat(settlementHandler.options().maxRunDuration()).isGreaterThan(worstCase);
    }

    @Test
    @DisplayName("application.yml 주석 예시(DAILY 07:00 Asia/Seoul · 빈 payload)는 플래너 스케줄 검증을 통과한다")
    void documentedScheduleExampleIsValid() {
        assertThatCode(() -> new JobProperties.Planner.Schedule("SETTLEMENT_RECONCILE", JobProperties.Planner.Cadence.DAILY, LocalTime.of(7, 0),
            ZoneId.of("Asia/Seoul"), null, null, "{}", 0)).doesNotThrowAnyException();
    }
}
