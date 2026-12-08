package com.commercefoundry.domainlayer.aiusage.application.service;

import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageSettleCommand;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageOperationReservation;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageReservation;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageSettleResult;
import com.commercefoundry.domainlayer.aiusage.application.port.in.AiUsageMeterUseCase;
import com.commercefoundry.domainlayer.aiusage.application.port.in.AiUsageReservationOperationUseCase;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.AiUsageMeterProcessor;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCall;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * in-process 계량({@code AiUsageMeteringInterceptor})의 예약 · 정산. 돈 경로(재시도 루프 · 트랜잭션)는 원장 internal API 와 같이 쓰는
 * {@link AiUsageMeterProcessor} 에 있고, 여기에는 in-process 진입에만 있는 인터럽트 플래그 처리만 남는다 (#222 A1).
 */
@Service
@RequiredArgsConstructor
public class AiUsageMeterFacade implements AiUsageMeterUseCase, AiUsageReservationOperationUseCase {

    private final AiUsageMeterProcessor aiUsageMeterProcessor;

    /**
     * 바깥 트랜잭션에 합류하지 않는다({@code NOT_SUPPORTED}) — 시도 하나가 트랜잭션 하나다({@link AiUsageMeterProcessor#reserve},
     * {@code architecture-guide.md} §3 Facade 트랜잭션 예외). ai-core 를 부른 작업 핸들러가 트랜잭션 안에 있어도 그 트랜잭션을 잠시 내려 둔다.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AiUsageReservation reserve(AiUsageReserveCommand command) {
        return aiUsageMeterProcessor.reserve(command, AiUsageCall.LOCAL_OWNER_SERVICE);
    }

    @Override
    public AiUsageOperationReservation reserveOperation(AiUsageReserveCommand command, String operationKey) {
        return aiUsageMeterProcessor.reserveOperation(command, AiUsageCall.LOCAL_OWNER_SERVICE, operationKey);
    }

    /**
     * 호출 행 닫기 · 월 카운터 이동 · 임계 판정이 한 트랜잭션이다({@link AiUsageMeterProcessor#settle}).
     *
     * <p>ai-core 는 인터럽트 플래그가 켜진 스레드에서 정산을 부를 수 있다. 플래그가 켜진 채 트랜잭션을 열면 커넥션 풀 대기가 인터럽트로 실패할 수 있어,
     * 트랜잭션을 열기 <b>전에</b> 플래그를 내려 두고 끝나면(예외여도) 되살린다 — Processor 가 선언형 {@code @Transactional} 대신 메서드 안에서 트랜잭션을 여는 이유다.
     */
    @Override
    public AiUsageSettleResult settle(AiUsageSettleCommand command) {
        boolean interrupted = Thread.interrupted();
        try {
            return aiUsageMeterProcessor.settle(command, AiUsageCall.LOCAL_OWNER_SERVICE);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
