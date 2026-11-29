package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.info.ClaimRefundRecordingObservationInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRefundRecordingFailurePort;
import com.commercefoundry.domainlayer.order.application.port.out.query.ClaimRefundRecordingObservationQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.global.properties.ClaimRefundRecordingAlertProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 환불 기록 연속 실패 관측 (#727, {@code order-flow-guide.md} §5 "환불 기록 연속 실패 경보"). 재시도 스케줄러가 한 클레임을 다시 보낸 결과만 본다 —
 * 503 {@code ORDER_036} 이면 횟수를 올리고, 성공 · 다른 결과면 지운다. 기준 횟수에 <b>닿은 그 한 번</b>만 ERROR 경보 로그를 남긴다(넘어선 뒤 반복은 남기지 않는다).
 *
 * <p>클레임 상태 · 실패 횟수 · lease 를 바꾸지 않는 관측 전용이다. 각 호출은 자기 짧은 트랜잭션(REQUIRES_NEW)이라 실패해도 재시도 흐름에 번지지 않는다 —
 * 호출자는 예외를 삼킨다. 로그에는 클레임 아이디 · 유형 · 횟수만 싣고 주문 · 고객 · 금액은 싣지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ClaimRefundRecordingFailureProcessor {

    private final ClaimRefundRecordingFailurePort claimRefundRecordingFailurePort;
    private final ClaimRefundRecordingAlertProperties properties;
    private final Clock clock;

    /** 환불 기록이 또 반영되지 못했다. 올린 뒤의 연속 횟수를 돌려준다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public int recordUnavailable(Claim claim) {
        int consecutive = claimRefundRecordingFailurePort.recordFailure(claim.id(), clock.instant());
        if (consecutive == properties.threshold()) {
            log.error("claim refund recording keeps failing, operator check needed. claimId={}, type={}, consecutive={}", claim.id(), claim.type(),
                consecutive);
        }
        return consecutive;
    }

    /** 연속이 끊겼다 — 성공했거나 다른 결과가 났다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public void clear(long claimId) {
        claimRefundRecordingFailurePort.clear(claimId);
    }

    /** 운영 관측 — 한 문장 · 한 스냅숏이다. */
    @Transactional(readOnly = true, timeout = 2)
    public ClaimRefundRecordingObservationInfo observe() {
        // PostgreSQL timestamp 정밀도는 마이크로초다. 같은 기준 시각을 쿼리와 응답에 함께 쓴다.
        Instant observedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        ClaimRefundRecordingObservationQueryResult result = claimRefundRecordingFailurePort.observe(properties.threshold(), observedAt);
        return new ClaimRefundRecordingObservationInfo(observedAt, properties.threshold(), result.stuckCount(), result.oldestFirstFailedAt());
    }
}
