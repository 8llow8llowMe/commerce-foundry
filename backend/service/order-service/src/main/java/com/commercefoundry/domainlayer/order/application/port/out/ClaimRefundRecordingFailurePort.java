package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.application.port.out.query.ClaimRefundRecordingObservationQueryResult;
import java.time.Instant;

/** 클레임 환불 기록 연속 실패 관측 저장소 (#727). 클레임 상태와 무관한 관측 전용 기록이다. */
public interface ClaimRefundRecordingFailurePort {

    /** 한 번 더 실패했다 — 없으면 1 로 만든다. 올린 뒤의 연속 횟수를 돌려준다. 호출자 트랜잭션 안에서만 부른다. */
    int recordFailure(long claimId, Instant failedAt);

    /** 연속이 끊겼다(성공 · 다른 결과) — 행을 지운다. 없으면 아무 일도 없다. 호출자 트랜잭션 안에서만 부른다. */
    void clear(long claimId);

    /** 관측 시각까지 기준 횟수 이상 잇달아 실패해 아직 재시도 중인 클레임 수와 가장 이른 첫 실패 시각. */
    ClaimRefundRecordingObservationQueryResult observe(int threshold, Instant observedAt);
}
