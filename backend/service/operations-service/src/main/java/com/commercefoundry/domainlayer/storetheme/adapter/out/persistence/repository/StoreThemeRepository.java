package com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.entity.StoreThemeEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StoreThemeRepository extends JpaRepository<StoreThemeEntity, Long> {
}
