package com.commercefoundry.domainlayer.settlement.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementMismatchAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.request.SettlementMismatchResolveRequest;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.presenter.SettlementAdminPresenter;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchResolveCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementMismatchAdminInfo;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminAuditProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminQueryProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementMismatchResolveProcessor;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.CannotAcquireLockException;

/**
 * 어드민 정산 Facade 의 불일치 직접 해소 (#219 PR3b) — 감사 줄은 성공 · 실패 모두 한 줄이고, 해소 사유 · 예외 메시지 원문은 어디에도 싣지 않는다.
 * 감사 형식(수집기 계약: {@code action · actorMemberId · target · result} 네 칸)도 여기서 실제 로거로 확인한다.
 */
class SettlementAdminFacadeTest {

    private static final long ADMIN = 7L;
    private static final long MISMATCH_ID = 42L;
    private static final String REASON = "SECRET_REASON order=가짜주문 phone=가짜번호 key=tgen_secret_full_payment_key";
    private static final SettlementMismatchResolveCommand COMMAND = new SettlementMismatchResolveCommand(MISMATCH_ID, ADMIN, REASON);
    private static final Instant AT = Instant.parse("2026-11-21T00:00:00Z");

    private final SettlementMismatchResolveProcessor resolveProcessor = mock(SettlementMismatchResolveProcessor.class);
    private final SettlementAdminAuditProcessor auditProcessor = mock(SettlementAdminAuditProcessor.class);
    private final SettlementAdminFacade facade = new SettlementAdminFacade(mock(SettlementAdminQueryProcessor.class), resolveProcessor, auditProcessor,
        new SettlementAdminPresenter());

    @Test
    @DisplayName("직접 해소 성공 — 처리가 끝난 뒤 감사 true 한 번, 응답은 방금 저장한 불일치 한 건(식별자 문자열 · 사유 포함)이다")
    void resolveAuditsSuccessAfterProcessing() {
        when(resolveProcessor.resolve(MISMATCH_ID, ADMIN, REASON)).thenReturn(resolvedInfo());

        SettlementMismatchAdminItem item = facade.resolve(COMMAND);

        var order = inOrder(resolveProcessor, auditProcessor);
        order.verify(resolveProcessor).resolve(MISMATCH_ID, ADMIN, REASON);
        order.verify(auditProcessor).mismatchResolved(ADMIN, MISMATCH_ID, true);
        verify(auditProcessor, never()).mismatchResolved(ADMIN, MISMATCH_ID, false);
        assertThat(item.mismatchId()).isEqualTo("42");
        assertThat(item.status().code()).isEqualTo("RESOLVED");
        assertThat(item.resolution().code()).isEqualTo("MANUAL");
        assertThat(item.resolutionNote()).isEqualTo(REASON);
        assertThat(item.paymentKey()).isEqualTo("tgen_sec***");
    }

    @Test
    @DisplayName("직접 해소 실패(없음 · 이미 해결 · 동시 수정 · 예상 못 한 오류) — 감사 false 한 번이고 예외를 그대로 올린다")
    void resolveAuditsFailureAndRethrows() {
        for (SettlementErrorCode code : new SettlementErrorCode[] {SettlementErrorCode.MISMATCH_NOT_FOUND, SettlementErrorCode.MISMATCH_ALREADY_RESOLVED,
            SettlementErrorCode.MISMATCH_RESOLVE_CONFLICT}) {
            // 같은 호출을 다시 스텁하므로 when(...) 이 아니라 doThrow(...) 다 — when 안의 호출이 앞 스텁의 예외를 던진다
            doThrow(new SettlementException(code)).when(resolveProcessor).resolve(MISMATCH_ID, ADMIN, REASON);

            assertThatThrownBy(() -> facade.resolve(COMMAND)).isInstanceOfSatisfying(SettlementException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
        }
        doThrow(new CannotAcquireLockException("DB 오류")).when(resolveProcessor).resolve(MISMATCH_ID, ADMIN, REASON);

        assertThatThrownBy(() -> facade.resolve(COMMAND)).isInstanceOf(CannotAcquireLockException.class);

        verify(auditProcessor, times(4)).mismatchResolved(ADMIN, MISMATCH_ID, false);
        verify(auditProcessor, never()).mismatchResolved(ADMIN, MISMATCH_ID, true);
    }

    @Test
    @DisplayName("실제 감사 Processor — admin.audit INFO 네 칸(대상은 settlement-mismatch:<아이디>)이고 실패 경로도 한 줄이며 사유 · 예외 메시지 · 결제키 원문이 없다")
    void realAuditLinesCarryNoReasonOrExceptionText() {
        Logger auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        Logger facadeLogger = (Logger) LoggerFactory.getLogger(SettlementAdminFacade.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLogger.addAppender(appender);
        facadeLogger.addAppender(appender);
        try {
            SettlementAdminFacade real = new SettlementAdminFacade(mock(SettlementAdminQueryProcessor.class), resolveProcessor, new SettlementAdminAuditProcessor(),
                new SettlementAdminPresenter());
            when(resolveProcessor.resolve(MISMATCH_ID, ADMIN, REASON)).thenReturn(resolvedInfo());
            real.resolve(COMMAND);
            doThrow(new CannotAcquireLockException("SECRET_EXCEPTION", new IllegalStateException("SECRET_CAUSE"))).when(resolveProcessor).resolve(43L, ADMIN, REASON);
            assertThatThrownBy(() -> real.resolve(new SettlementMismatchResolveCommand(43L, ADMIN, REASON))).isInstanceOf(CannotAcquireLockException.class);
        } finally {
            auditLogger.detachAppender(appender);
            facadeLogger.detachAppender(appender);
            appender.stop();
        }

        assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
            "action=SETTLEMENT_MISMATCH_RESOLVE actorMemberId=7 target=settlement-mismatch:42 result=SUCCESS",
            "action=SETTLEMENT_MISMATCH_RESOLVE actorMemberId=7 target=settlement-mismatch:43 result=FAILURE");
        assertThat(appender.list).allSatisfy(event -> {
            assertThat(event.getLoggerName()).isEqualTo("admin.audit");
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getFormattedMessage()).doesNotContain("SECRET", "가짜", "tgen_secret_full_payment_key");
            assertThat(event.getThrowableProxy()).isNull();
        });
        assertThat(SettlementAdminAuditProcessor.MISMATCH_RESOLVE).isEqualTo("SETTLEMENT_MISMATCH_RESOLVE");
    }

    @Test
    @DisplayName("명령 · 요청 DTO · Info 의 toString 은 해소 사유 원문을 싣지 않는다")
    void toStringsHideReason() {
        assertThat(COMMAND.toString()).doesNotContain("SECRET_REASON", "가짜").contains("mismatchId=42", "adminMemberId=7");
        assertThat(new SettlementMismatchResolveRequest(REASON).toString()).doesNotContain("SECRET_REASON", "가짜");
        assertThat(resolvedInfo().toString()).doesNotContain("SECRET_REASON", "가짜");
    }

    private static SettlementMismatchAdminInfo resolvedInfo() {
        return new SettlementMismatchAdminInfo(MISMATCH_ID, LocalDate.parse("2026-11-20"), "tgen_sec***", 9L, SettlementMismatchType.AMOUNT,
            SettlementMismatchStatus.RESOLVED, SettlementMismatchResolution.MANUAL, 129_000, 100_000, CurrencyCode.KRW, AT, AT.plusSeconds(60), REASON);
    }
}
