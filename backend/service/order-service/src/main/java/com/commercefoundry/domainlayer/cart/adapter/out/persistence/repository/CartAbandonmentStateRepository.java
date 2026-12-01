package com.commercefoundry.domainlayer.cart.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.cart.adapter.out.persistence.entity.CartAbandonmentStateEntity;
import com.commercefoundry.domainlayer.cart.domain.model.CartAbandonmentCandidate;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.LockOptions;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

public interface CartAbandonmentStateRepository extends JpaRepository<CartAbandonmentStateEntity, Long> {

    /** Hibernate HQL로 유니크 키 충돌을 피하고 장바구니 변경 트랜잭션을 유지한다. */
    @Modifying
    @Query("""
        insert into CartAbandonmentStateEntity (memberId, generation, lastActivityAt)
        values (:memberId, :generation, :activityAt)
        on conflict do nothing
        """)
    int insertIfAbsent(long memberId, UUID generation, Instant activityAt);

    @Query("""
        select state.generation from CartAbandonmentStateEntity state
        where state.memberId = :memberId and state.checkoutInvalidatedAt is null
        and exists (select item.id from CartItemEntity item where item.memberId = :memberId)
        """)
    Optional<UUID> findActiveGeneration(long memberId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select state from CartAbandonmentStateEntity state
        where state.memberId = :memberId and state.generation = :generation and state.checkoutInvalidatedAt is null
        """)
    Optional<CartAbandonmentStateEntity> lockActiveGeneration(long memberId, UUID generation);

    @Query("""
        select new com.commercefoundry.domainlayer.cart.domain.model.CartAbandonmentCandidate(state.memberId, state.generation, state.lastActivityAt)
        from CartAbandonmentStateEntity state
        where state.triggerRecordedAt is null and state.checkoutInvalidatedAt is null
          and state.lastActivityAt > :eligibleFrom and state.lastActivityAt <= :cutoff
          and (state.lastActivityAt, state.memberId) > (:afterActivityAt, :afterMemberId)
          and exists (select item.id from CartItemEntity item where item.memberId = state.memberId)
        order by state.lastActivityAt, state.memberId
        """)
    List<CartAbandonmentCandidate> findDue(Instant eligibleFrom, Instant cutoff, Instant afterActivityAt, long afterMemberId, Limit limit);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "" + LockOptions.SKIP_LOCKED))
    @Query("""
        select state from CartAbandonmentStateEntity state
        where state.memberId = :memberId and state.generation = :generation
        """)
    Optional<CartAbandonmentStateEntity> tryLockGeneration(long memberId, UUID generation);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select state from CartAbandonmentStateEntity state where state.memberId = :memberId")
    Optional<CartAbandonmentStateEntity> lockByMemberId(long memberId);
}
