package com.commercefoundry.domainlayer.product.adapter.out.persistence;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.RestockAlertSubscriptionEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.RestockAlertSubscriptionRepository;
import com.commercefoundry.domainlayer.product.application.mapper.RestockAlertSubscriptionMapper;
import com.commercefoundry.domainlayer.product.application.port.out.RestockAlertSubscriptionRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.RestockAlertSubscription;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RestockAlertSubscriptionRepositoryAdapter implements RestockAlertSubscriptionRepositoryPort {

    /** IN 절 바인드 수 상한 — PostgreSQL 바인드 한도와 패딩(2의 거듭제곱)을 넉넉히 밑돈다. */
    static final int DELETE_CHUNK = 1000;

    private final RestockAlertSubscriptionRepository repository;
    private final RestockAlertSubscriptionMapper mapper;
    private final EntityManager entityManager;

    @Override
    public Optional<RestockAlertSubscription> findByMemberAndSku(long memberId, long skuId) {
        return repository.findByMemberIdAndSkuId(memberId, skuId).map(mapper::toDomain);
    }

    @Override
    public long countLimitedByMember(long memberId) {
        return repository.countLimitedByMemberId(memberId);
    }

    @Override
    public List<RestockAlertSubscription> findAllByMemberAndProduct(long memberId, long productId) {
        return repository.findAllByMemberIdAndProductId(memberId, productId).stream().map(mapper::toDomain).toList();
    }

    /**
     * 저장 직후 DB 에서 다시 읽는다. 감사 리스너가 채운 생성 시각은 메모리에서 나노초까지 있지만 칸은 마이크로초라,
     * 그대로 돌려주면 첫 응답과 재신청(DB 값) 응답의 신청 시각이 달라진다.
     */
    @Override
    public RestockAlertSubscription insert(RestockAlertSubscription subscription) {
        RestockAlertSubscriptionEntity saved = repository.saveAndFlush(mapper.toEntity(subscription));
        entityManager.refresh(saved);
        return mapper.toDomain(saved);
    }

    @Override
    public void delete(long memberId, long skuId) {
        repository.deleteByMemberAndSku(memberId, skuId);
    }

    @Override
    public int deleteAllByMember(long memberId) {
        return repository.deleteAllByMember(memberId);
    }

    @Override
    public List<RestockAlertSubscription> findAllBySku(long skuId) {
        return repository.findAllBySkuIdOrderByIdAsc(skuId).stream().map(mapper::toDomain).toList();
    }

    @Override
    public void deleteAll(List<Long> subscriptionIds) {
        for (int start = 0; start < subscriptionIds.size(); start += DELETE_CHUNK) {
            repository.deleteByIdIn(subscriptionIds.subList(start, Math.min(subscriptionIds.size(), start + DELETE_CHUNK)));
        }
    }
}
