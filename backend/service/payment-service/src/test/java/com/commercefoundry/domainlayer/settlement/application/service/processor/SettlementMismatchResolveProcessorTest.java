package com.commercefoundry.domainlayer.settlement.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementMismatchAdminInfo;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchResolutionRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDetection;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolutionRecord;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** 불일치 직접 해소 Processor (#219 PR3b) — 저장 포트는 메모리 가짜다. 결제키 · 사유는 합성 값이다. */
class SettlementMismatchResolveProcessorTest {

    private static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    private static final Instant DETECTED = Instant.parse("2026-11-21T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");
    private static final String KEY = "tgen_resolve_processor_0001";
    private static final String NOTE = "SECRET_NOTE PG 정산서 확인";
    private static final long ADMIN = 9_001L;

    private final FakeResolutions port = new FakeResolutions();
    private final SettlementMismatchResolveProcessor processor = new SettlementMismatchResolveProcessor(port, new SnowflakeIdGenerator(1, 1),
        Clock.fixed(NOW, ZoneOffset.UTC));
    private final Logger processorLogger = (Logger) LoggerFactory.getLogger(SettlementMismatchResolveProcessor.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void captureLogs() {
        appender.start();
        processorLogger.addAppender(appender);
    }

    @AfterEach
    void releaseLogs() {
        processorLogger.detachAppender(appender);
        appender.stop();
    }

    @Test
    @DisplayName("미해결 불일치를 직접 해소로 닫고 해소 이력 한 행을 더한다 — 금액 · 발견 시각은 그대로, 응답 Info 의 결제키는 가려져 있다")
    void resolvesOpenMismatchAndAppendsHistory() {
        port.rows.put(7L, open(7L, 129_000, 100_000));

        SettlementMismatchAdminInfo info = processor.resolve(7L, ADMIN, NOTE);

        SettlementMismatch row = port.rows.get(7L);
        assertThat(row.status()).isEqualTo(SettlementMismatchStatus.RESOLVED);
        assertThat(row.resolution()).isEqualTo(SettlementMismatchResolution.MANUAL);
        assertThat(row.resolvedBy()).isEqualTo(ADMIN);
        assertThat(row.resolutionNote()).isEqualTo(NOTE);
        assertThat(row.resolvedAt()).isEqualTo(NOW);
        assertThat(row.detectedAt()).isEqualTo(DETECTED);
        assertThat(port.history).singleElement().satisfies(record -> {
            assertThat(record.mismatchId()).isEqualTo(7L);
            assertThat(record.resolvedBy()).isEqualTo(ADMIN);
            assertThat(record.note()).isEqualTo(NOTE);
            assertThat(record.expectedAmount()).isEqualTo(129_000);
            assertThat(record.actualAmount()).isEqualTo(100_000);
            assertThat(record.currency()).isEqualTo(CurrencyCode.KRW);
            assertThat(record.resolvedAt()).isEqualTo(NOW);
            assertThat(record.id()).isPositive();
        });
        assertThat(info.mismatchId()).isEqualTo(7L);
        assertThat(info.maskedPaymentKey()).isEqualTo("tgen_res***").doesNotContain(KEY);
        assertThat(info.status()).isEqualTo(SettlementMismatchStatus.RESOLVED);
        assertThat(info.resolution()).isEqualTo(SettlementMismatchResolution.MANUAL);
        assertThat(info.resolutionNote()).isEqualTo(NOTE);
        assertThat(info.resolvedAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("없는 불일치는 404 SETTLEMENT_005 이고 아무것도 쓰지 않는다")
    void unknownMismatchIsNotFound() {
        assertThatThrownBy(() -> processor.resolve(404L, ADMIN, NOTE)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.MISMATCH_NOT_FOUND));

        assertThat(port.saves).isZero();
        assertThat(port.history).isEmpty();
    }

    @Test
    @DisplayName("이미 해결된 불일치(자동 · 직접)는 409 SETTLEMENT_006 이고 행 · 이력을 바꾸지 않는다 — 두 번째 해소가 첫 사유를 덮지 않는다")
    void alreadyResolvedIsConflict() {
        SettlementMismatch auto = open(7L, 1, 2).autoClear(DETECTED);
        SettlementMismatch manual = open(8L, 1, 2).resolveManually(ADMIN, "먼저 닫음", DETECTED);
        port.rows.put(7L, auto);
        port.rows.put(8L, manual);

        for (long id : new long[] {7L, 8L}) {
            assertThatThrownBy(() -> processor.resolve(id, 9_002L, NOTE)).isInstanceOfSatisfying(SettlementException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.MISMATCH_ALREADY_RESOLVED));
        }

        assertThat(port.rows.get(7L)).isSameAs(auto);
        assertThat(port.rows.get(8L)).isSameAs(manual);
        assertThat(port.saves).isZero();
        assertThat(port.history).isEmpty();
    }

    @Test
    @DisplayName("읽은 뒤 재대사가 같은 행을 먼저 바꿔 저장이 충돌하면 409 SETTLEMENT_007 이고 이력을 남기지 않는다")
    void concurrentModificationIsConflict() {
        SettlementMismatch open = open(7L, 129_000, 100_000);
        port.rows.put(7L, open);
        port.conflict = true;

        assertThatThrownBy(() -> processor.resolve(7L, ADMIN, NOTE)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.MISMATCH_RESOLVE_CONFLICT));

        assertThat(port.rows.get(7L)).isSameAs(open);
        assertThat(port.history).isEmpty();
    }

    @Test
    @DisplayName("로그에는 불일치 아이디 · 종류 · 관리자 아이디만 남기고 해소 사유 · 결제키는 싣지 않는다")
    void logsCarryNoNoteNorPaymentKey() {
        port.rows.put(7L, open(7L, 129_000, 100_000));

        processor.resolve(7L, ADMIN, NOTE);

        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains("mismatchId=7", "adminMemberId=9001").doesNotContain("SECRET_NOTE", KEY);
            assertThat(event.getThrowableProxy()).isNull();
        });
    }

    private static SettlementMismatch open(long id, long expected, long actual) {
        return SettlementMismatch.open(id, SOLD_DATE, new SettlementDetection(KEY, 9_000_000_001L, SettlementMismatchType.AMOUNT, expected, actual),
            CurrencyCode.KRW, DETECTED);
    }

    static final class FakeResolutions implements SettlementMismatchResolutionRepositoryPort {

        final Map<Long, SettlementMismatch> rows = new LinkedHashMap<>();
        final List<SettlementMismatchResolutionRecord> history = new ArrayList<>();
        boolean conflict;
        int saves;

        @Override
        public Optional<SettlementMismatch> findMismatchById(long mismatchId) {
            return Optional.ofNullable(rows.get(mismatchId));
        }

        @Override
        public SettlementMismatch saveManualResolution(SettlementMismatch resolved, SettlementMismatchResolutionRecord record) {
            if (conflict) {
                throw new SettlementException(SettlementErrorCode.MISMATCH_RESOLVE_CONFLICT);
            }
            saves++;
            rows.put(resolved.id(), resolved);
            history.add(record);
            return resolved;
        }
    }
}
