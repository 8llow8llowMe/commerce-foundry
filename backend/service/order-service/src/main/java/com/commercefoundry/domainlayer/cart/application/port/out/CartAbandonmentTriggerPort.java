package com.commercefoundry.domainlayer.cart.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface CartAbandonmentTriggerPort {

    /** 호출자의 트랜잭션에 참가해 outbox에 트리거를 기록한다. */
    void enqueue(long memberId, UUID generation, Instant occurredAt);
}
