package com.commercefoundry.domainlayer.cart.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.cart.adapter.out.persistence.entity.CartAbandonmentStateEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface CartAbandonmentStateRepository extends JpaRepository<CartAbandonmentStateEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select state from CartAbandonmentStateEntity state where state.memberId = :memberId")
    Optional<CartAbandonmentStateEntity> lockByMemberId(long memberId);
}
