package com.commercefoundry.domainlayer.cart.adapter.out.persistence;

import com.commercefoundry.domainlayer.cart.adapter.out.persistence.entity.CartAbandonmentStateEntity;
import com.commercefoundry.domainlayer.cart.adapter.out.persistence.repository.CartAbandonmentStateRepository;
import com.commercefoundry.domainlayer.cart.adapter.out.persistence.repository.CartItemRepository;
import com.commercefoundry.domainlayer.cart.application.exception.CartErrorCode;
import com.commercefoundry.domainlayer.cart.application.exception.CartException;
import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentMutationPort;
import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentStorePort;
import com.commercefoundry.domainlayer.cart.domain.model.CartAbandonmentCandidate;
import com.commercefoundry.domainlayer.cart.domain.model.CartAbandonmentState;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class CartAbandonmentStoreAdapter implements CartAbandonmentStorePort, CartAbandonmentMutationPort {

    private final CartAbandonmentStateRepository stateRepository;
    private final CartItemRepository itemRepository;
    private final Clock clock;

    @Override
    public boolean lockForMutation(long memberId) {
        // 동시에 첫 변경을 할 때 중복 키로 트랜잭션이 중단되지 않게 같은 트랜잭션에서 준비 행을 넣는다.
        boolean inserted = stateRepository.insertIfAbsent(memberId, UUID.randomUUID(), clock.instant()) == 1;
        // 기다리는 동안 탈퇴 정리(#1926)가 행을 지우고 커밋하면 비어 있다.
        stateRepository.lockByMemberId(memberId).orElseThrow(() -> new CartException(CartErrorCode.CART_CONCURRENTLY_MODIFIED));
        return inserted;
    }

    @Override
    public void rotateGeneration(long memberId) {
        stateRepository.findById(memberId).orElseThrow().rotateGeneration(UUID.randomUUID(), clock.instant());
    }

    @Override
    public void discardProvisionalState(long memberId) {
        deleteState(memberId);
    }

    @Override
    public void deleteState(long memberId) {
        stateRepository.deleteById(memberId);
        // 같은 트랜잭션의 다음 준비 행 INSERT 전에 삭제를 반영한다.
        stateRepository.flush();
    }

    @Override
    public Optional<CartAbandonmentState> lock(long memberId) {
        return stateRepository.lockByMemberId(memberId).map(CartAbandonmentStoreAdapter::toState);
    }

    @Override
    public List<CartAbandonmentCandidate> findDue(Instant eligibleFrom, Instant cutoff, Instant afterActivityAt, long afterMemberId, int limit) {
        return stateRepository.findDue(eligibleFrom, cutoff, afterActivityAt, afterMemberId, Limit.of(limit));
    }

    @Override
    public Optional<CartAbandonmentState> tryLockGeneration(long memberId, UUID generation) {
        return stateRepository.tryLockGeneration(memberId, generation).map(CartAbandonmentStoreAdapter::toState);
    }

    private static CartAbandonmentState toState(CartAbandonmentStateEntity entity) {
        return new CartAbandonmentState(entity.getGeneration(), entity.getLastActivityAt(), entity.getTriggerRecordedAt(),
            entity.getCheckoutInvalidatedAt());
    }

    @Override
    public Optional<UUID> findActiveGeneration(long memberId) {
        return stateRepository.findActiveGeneration(memberId);
    }

    @Override
    public void invalidateForCheckout(long memberId, UUID generation) {
        stateRepository.lockActiveGeneration(memberId, generation)
            .ifPresent(state -> state.invalidateByCheckout(clock.instant()));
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
