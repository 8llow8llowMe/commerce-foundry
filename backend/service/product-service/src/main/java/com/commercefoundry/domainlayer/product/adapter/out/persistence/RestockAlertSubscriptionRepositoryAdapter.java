package com.commercefoundry.domainlayer.product.adapter.out.persistence;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.RestockAlertSubscriptionRepository;
import com.commercefoundry.domainlayer.product.application.mapper.RestockAlertSubscriptionMapper;
import com.commercefoundry.domainlayer.product.application.port.out.RestockAlertSubscriptionRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.RestockAlertSubscription;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RestockAlertSubscriptionRepositoryAdapter implements RestockAlertSubscriptionRepositoryPort {

    private final RestockAlertSubscriptionRepository repository;
    private final RestockAlertSubscriptionMapper mapper;

    @Override
    public Optional<RestockAlertSubscription> findByMemberAndSku(long memberId, long skuId) {
        return repository.findByMemberIdAndSkuId(memberId, skuId).map(mapper::toDomain);
    }

    @Override
    public long countByMember(long memberId) {
        return repository.countByMemberId(memberId);
    }

    @Override
    public List<RestockAlertSubscription> findAllByMemberAndProduct(long memberId, long productId) {
        return repository.findAllByMemberIdAndProductId(memberId, productId).stream().map(mapper::toDomain).toList();
    }

    @Override
    public RestockAlertSubscription insert(RestockAlertSubscription subscription) {
        return mapper.toDomain(repository.saveAndFlush(mapper.toEntity(subscription)));
    }

    @Override
    public void delete(long memberId, long skuId) {
        repository.deleteByMemberAndSku(memberId, skuId);
    }
}
