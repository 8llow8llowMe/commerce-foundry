package com.commercefoundry.domainlayer.cart.application.port.out;

import com.commercefoundry.domainlayer.cart.domain.model.CartAbandonmentState;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface CartAbandonmentStorePort {

    /** 트랜잭션이 끝날 때까지 회원별 회차 행을 잠근다. */
    Optional<CartAbandonmentState> lock(long memberId);

    Optional<UUID> findActiveGeneration(long memberId);

    void invalidateForCheckout(long memberId, UUID generation);

    boolean hasCartItems(long memberId);

    /** 잠근 회차에 아직 기록이 없을 때만 outbox 기록 시각을 남긴다. */
    boolean markTriggerRecorded(long memberId, UUID generation, Instant recordedAt);
}
