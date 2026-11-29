package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ReorderSuggestionEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.custom.ReorderSuggestionCustomRepository;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReorderSuggestionRepository extends JpaRepository<ReorderSuggestionEntity, Long>, ReorderSuggestionCustomRepository {
}
