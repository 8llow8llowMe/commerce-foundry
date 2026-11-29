package com.commercefoundry.domainlayer.notification.application.port.out;

import java.time.Duration;
import java.time.Instant;

/** 상담원 이관 알림의 중복 방지 · 재이관 억제 기록 (#471-B2). 모두 호출자 트랜잭션에 참여한다. */
public interface CsHandoffAlertPort {

    /** 이 이관 회차를 이미 받았는지. */
    boolean exists(long handoffId);

    /**
     * 이 대화를 지금 알려도 되는지 판정하고, 된다면 마지막 알림 시각을 지금으로 바꾼다. 처음 보는 대화면 행을 만든다 —
     * 같은 대화의 첫 이벤트가 동시에 오면 한쪽의 INSERT 가 기본키 충돌로 실패한다(호출자 재시도).
     */
    boolean claim(long conversationId, Instant now, Duration window);

    /** 이 이관 회차를 기록한다. 같은 회차가 동시에 오면 기본키 충돌로 한쪽이 실패한다. */
    void record(long handoffId, long conversationId, boolean notified, Instant requestedAt);
}
