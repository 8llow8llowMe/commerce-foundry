package com.commercefoundry.domainlayer.aiusage.application.port.in;

import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageOperationReservation;

/** 외부 계량과 구분되는 Operations 내부 작업 키 예약 진입점. */
public interface AiUsageReservationOperationUseCase {

    /** 모델 전송은 {@code permitsDispatch()}가 참인 최초 승인에서만 가능하다. */
    AiUsageOperationReservation reserveOperation(AiUsageReserveCommand command, String operationKey);
}
