package com.commercefoundry.domainlayer.cart.domain.model;

import java.time.Instant;
import java.util.UUID;

/** 잠금 없이 읽은 후보 스냅숏. 기록 트랜잭션에서 같은 회차인지 다시 확인한다. */
public record CartAbandonmentCandidate(long memberId, UUID generation, Instant lastActivityAt) {
}
