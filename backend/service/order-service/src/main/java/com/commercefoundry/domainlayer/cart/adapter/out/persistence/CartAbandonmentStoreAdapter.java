package com.commercefoundry.domainlayer.cart.adapter.out.persistence;

import com.commercefoundry.domainlayer.cart.adapter.out.persistence.repository.CartAbandonmentStateRepository;
import com.commercefoundry.domainlayer.cart.adapter.out.persistence.repository.CartItemRepository;
import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentStorePort;
import com.commercefoundry.domainlayer.cart.domain.model.CartAbandonmentState;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class CartAbandonmentStoreAdapter implements CartAbandonmentStorePort {

    private final CartAbandonmentStateRepository stateRepository;
    private final CartItemRepository itemRepository;

    @Override
    public Optional<CartAbandonmentState> lock(long memberId) {
        return stateRepository.lockByMemberId(memberId)
            .map(state -> new CartAbandonmentState(state.getGeneration(), state.getLastActivityAt(), state.getTriggerRecordedAt()));
    }

    @Override
    public boolean hasCartItems(long memberId) {
        return itemRepository.existsByMemberId(memberId);
    }

    @Override
    public boolean markTriggerRecorded(long memberId, UUID generation, Instant recordedAt) {
        // lock() loads the managed row and holds its write lock until the caller commits.
        return stateRepository.findById(memberId)
            .filter(state -> state.getGeneration().equals(generation))
            .map(state -> state.recordTrigger(recordedAt))
            .orElse(false);
    }
}
