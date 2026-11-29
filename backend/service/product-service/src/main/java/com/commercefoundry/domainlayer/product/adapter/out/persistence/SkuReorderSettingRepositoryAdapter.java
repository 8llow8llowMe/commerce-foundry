package com.commercefoundry.domainlayer.product.adapter.out.persistence;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuReorderSettingRepository;
import com.commercefoundry.domainlayer.product.application.mapper.SkuReorderSettingMapper;
import com.commercefoundry.domainlayer.product.application.port.out.SkuReorderSettingRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.SkuReorderSetting;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SkuReorderSettingRepositoryAdapter implements SkuReorderSettingRepositoryPort {

    private final SkuReorderSettingRepository repository;
    private final SkuReorderSettingMapper mapper;
    private final Clock clock;

    @Override
    public Optional<SkuReorderSetting> findBySkuId(long skuId) {
        return repository.findById(skuId).map(mapper::toDomain);
    }

    @Override
    public SkuReorderSetting save(SkuReorderSetting setting) {
        int updated = repository.updateSetting(setting.skuId(), setting.leadTimeDays(), setting.incomingQuantity(), setting.incomingUpdatedAt(),
            clock.instant().truncatedTo(ChronoUnit.MICROS));
        if (updated == 0) {
            repository.saveAndFlush(mapper.toEntity(setting));
        }
        return findBySkuId(setting.skuId()).orElseThrow();
    }

    @Override
    public void delete(long skuId) {
        repository.deleteById(skuId);
    }
}
