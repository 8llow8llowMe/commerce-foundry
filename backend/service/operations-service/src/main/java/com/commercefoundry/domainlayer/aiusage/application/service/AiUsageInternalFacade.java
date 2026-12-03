package com.commercefoundry.domainlayer.aiusage.application.service;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.AiUsageReservationResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.AiUsageSettlementResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.presenter.AiUsageInternalPresenter;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageInternalReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageSettleCommand;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiBudgetExceededException;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageErrorCode;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException;
import com.commercefoundry.domainlayer.aiusage.application.info.AiBudgetAlert;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageReservation;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageSettleResult;
import com.commercefoundry.domainlayer.aiusage.application.port.in.AiUsageInternalUseCase;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.AiUsageMeterProcessor;
import com.commercefoundry.global.properties.AiUsageInternalProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 원장 internal API 의 예약 · 정산 (#222 A1). 돈 경로는 in-process 계량과 같은 {@link AiUsageMeterProcessor} 다 — 여기에는 internal 진입에만 있는 것
 * (호출 서비스 · 기능 허용 목록 판정, 원장 장애의 503 번역, 한도 로그)만 둔다.
 *
 * <p>트랜잭션을 걸지 않는다 — 예약은 시도마다, 정산은 한 번 Processor 가 자기 트랜잭션을 연다({@code architecture-guide.md} §3 Facade 트랜잭션 예외).
 * 요청 스레드라 인터럽트 플래그를 다루지 않는다(그 처리는 in-process {@code AiUsageMeterFacade#settle} 에만 있다).
 *
 * <p>로그에는 호출 서비스 · 허용된 기능 이름 · 상태 · 금액(micro-USD) · 예외 타입만 남긴다. 예외 메시지 · 원인은 싣지 않는다 — SQL · 값이 실릴 수 있다.
 * 요청에는 원문(프롬프트 · 응답 본문)이 없다 — 글자 수 · 장수 · 토큰 수뿐이다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiUsageInternalFacade implements AiUsageInternalUseCase {

    private final AiUsageMeterProcessor aiUsageMeterProcessor;
    private final AiUsageInternalProperties aiUsageInternalProperties;
    private final AiUsageInternalPresenter aiUsageInternalPresenter;

    /**
     * 허용 목록 판정이 먼저다 — 목록 밖이면 원장을 건드리지 않고 403 이다(닫힌 기본값: 목록이 비면 모든 예약이 403).
     * 원장 장애(DB · 트랜잭션) · 월 한도 · 단가 설정 누락({@link IllegalStateException})은 503 으로 바꾼다 — in-process 경로가 {@code METERING_FAILED} 로 바꾸는 실패와 같다.
     */
    @Override
    public AiUsageReservationResponse reserve(AiUsageInternalReserveCommand command) {
        String callerService = command.callerService();
        AiUsageReserveCommand reservation = command.reservation();
        if (!aiUsageInternalProperties.allows(callerService, reservation.feature())) {
            log.warn("ai usage internal reserve denied — feature not allowed. callerService={}", callerService);
            throw new AiUsageException(AiUsageErrorCode.FEATURE_NOT_ALLOWED);
        }
        AiUsageReservation reserved;
        try {
            reserved = aiUsageMeterProcessor.reserve(reservation, callerService);
        } catch (AiBudgetExceededException exception) {
            logBudgetRejected(callerService, reservation.feature(), exception);
            throw exception;
        } catch (DataAccessException | TransactionException | IllegalStateException exception) {
            log.warn("ai usage internal reserve failed. callerService={}, feature={}, error={}", callerService, reservation.feature(), exception.getClass().getName());
            throw new AiUsageException(AiUsageErrorCode.LEDGER_UNAVAILABLE);
        }
        return aiUsageInternalPresenter.reservation(reserved);
    }

    /**
     * 예약 기능이 비활성화된 뒤에도 해당 서비스를 소유자로 기록한 PENDING 호출은 정산한다.
     * 누락·기종결·소유 불일치에는 모두 {@code applied=false} 로 200을 반환한다.
     */
    @Override
    public AiUsageSettlementResponse settle(String callerService, AiUsageSettleCommand command) {
        AiUsageSettleResult result;
        try {
            result = aiUsageMeterProcessor.settle(command, callerService);
        } catch (DataAccessException | TransactionException | IllegalStateException exception) {
            log.warn("ai usage internal settle failed, reservation will be swept. callerService={}, status={}, error={}",
                callerService, command.outcome(), exception.getClass().getName());
            throw new AiUsageException(AiUsageErrorCode.LEDGER_UNAVAILABLE);
        }
        if (result.alert() != null) {
            logBudgetCrossed(result.alert());
        }
        return aiUsageInternalPresenter.settlement(result);
    }

    /**
     * 한도 거절 로그 — in-process 어댑터({@code AiUsageMeteringInterceptor})와 같은 기준이다. 예상치 하나가 한도보다 크면 설정 실수라 매번 WARN,
     * 이 달 첫 거절이면 누계를 실은 WARN 한 번, 그 밖의 거절은 DEBUG 다(거절마다의 WARN 은 호출한 서비스의 ai-core 가 남긴다).
     */
    private static void logBudgetRejected(String callerService, String feature, AiBudgetExceededException exception) {
        AiBudgetAlert alert = exception.getAlert();
        if (exception.isSingleCallOverLimit()) {
            log.warn("ai call estimate exceeds monthly budget — check max-tokens or budget. callerService={}, feature={}, estimateMicros={}, limitMicros={}",
                callerService, feature, exception.getEstimateCostMicros(), alert.limitMicros());
        } else if (alert.exceedCrossed()) {
            log.warn("ai monthly budget exceeded — ai calls are rejected until next month. period={}, reservedMicros={}, settledMicros={}, limitMicros={}",
                alert.period(), alert.reservedMicros(), alert.settledMicros(), alert.limitMicros());
        } else {
            log.debug("ai call rejected by monthly budget. callerService={}, feature={}, period={}, estimateMicros={}",
                callerService, feature, alert.period(), exception.getEstimateCostMicros());
        }
    }

    /** 정산으로 처음 넘은 임계 — 기간당 한 번만 온다. in-process 어댑터와 같은 문구다. */
    private static void logBudgetCrossed(AiBudgetAlert alert) {
        if (alert.exceedCrossed()) {
            log.warn("ai monthly budget reached. period={}, reservedMicros={}, settledMicros={}, limitMicros={}",
                alert.period(), alert.reservedMicros(), alert.settledMicros(), alert.limitMicros());
        } else if (alert.warnCrossed()) {
            log.warn("ai monthly budget warning threshold crossed. period={}, reservedMicros={}, settledMicros={}, limitMicros={}",
                alert.period(), alert.reservedMicros(), alert.settledMicros(), alert.limitMicros());
        }
    }
}
