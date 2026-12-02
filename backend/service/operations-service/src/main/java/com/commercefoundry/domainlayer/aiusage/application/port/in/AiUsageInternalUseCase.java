package com.commercefoundry.domainlayer.aiusage.application.port.in;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.AiUsageReservationResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.AiUsageSettlementResponse;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageInternalReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageSettleCommand;

/**
 * 원장 internal API (#222 A1) — operations 밖 서비스의 원격 계량 인터셉터가 AI 호출 앞뒤로 부른다. in-process 계량({@link AiUsageMeterUseCase})과
 * 같은 돈 경로를 쓴다.
 *
 * <p>v1 에서 하지 않는 것: 예약 멱등 키(유실된 예약은 {@code stale-after} 뒤 회수가 예상치로 닫는다 — 과대 계상 쪽으로만 틀린다),
 * 정산 호출자 범위 검사(그 원장 호출 아이디를 그 호출자가 예약했는지 보지 않는다), 한도 초과의 {@code Retry-After}.
 */
public interface AiUsageInternalUseCase {

    /**
     * 호출 서비스 · 기능이 허용 목록에 있을 때만 예상 비용만큼 월 한도를 예약한다.
     *
     * @throws com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException {@code FEATURE_NOT_ALLOWED}(403) · {@code BUDGET_EXCEEDED}(429) ·
     *                                                                                        {@code RESERVE_CONTENDED}(409) · {@code LEDGER_UNAVAILABLE}(503)
     */
    AiUsageReservationResponse reserve(AiUsageInternalReserveCommand command);

    /**
     * 결과로 호출을 닫는다. 멱등이다 — 없거나 이미 닫힌 호출이면 아무것도 바꾸지 않고 {@code applied=false} 다.
     *
     * @throws com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException {@code LEDGER_UNAVAILABLE}(503)
     */
    AiUsageSettlementResponse settle(AiUsageSettleCommand command);
}
