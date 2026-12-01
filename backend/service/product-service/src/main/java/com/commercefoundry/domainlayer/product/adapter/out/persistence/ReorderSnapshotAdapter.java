package com.commercefoundry.domainlayer.product.adapter.out.persistence;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ReorderSnapshotStateEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ReorderSuggestionEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ReorderSnapshotStateRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ReorderSuggestionRepository;
import com.commercefoundry.domainlayer.product.application.port.out.ReorderSnapshotPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ReorderSnapshotAdapter implements ReorderSnapshotPort {

    private final ReorderSnapshotStateRepository stateRepository;
    private final ReorderSuggestionRepository suggestionRepository;
    private final Clock clock;

    @Override
    public Optional<Instant> lockLastCalculatedAt() {
        return stateRepository.findByNameForUpdate(ReorderSnapshotStateEntity.DEFAULT_NAME).map(ReorderSnapshotStateEntity::getCalculatedAt);
    }

    @Override
    public Optional<StockReorderQueryResult.SnapshotState> findState() {
        return stateRepository.findById(ReorderSnapshotStateEntity.DEFAULT_NAME).map(state -> new StockReorderQueryResult.SnapshotState(
            state.getCalculatedAt(), state.getSalesWindowDays(), state.getDefaultLeadTimeDays(), state.getSafetyDays(), state.getCoverDays()));
    }

    @Override
    public Page<StockReorderQueryResult.SuggestionRow> findSuggestions(StockReorderPolicy.Status status, int page, int size) {
        return suggestionRepository.findSuggestions(status, PageRequest.of(page, size));
    }

    @Override
    public Optional<StockReorderQueryResult.ExplanationRow> findExplanationInput(long skuId) {
        return suggestionRepository.findExplanationInput(skuId);
    }

    @Override
    public void replace(Instant calculatedAt, StockReorderPolicy.Settings settings, List<StockReorderPolicy.Suggestion> suggestions, boolean stateExists) {
        if (stateExists) {
            stateRepository.updateState(ReorderSnapshotStateEntity.DEFAULT_NAME, calculatedAt, settings.salesWindowDays(), settings.defaultLeadTimeDays(),
                settings.safetyDays(), settings.coverDays(), suggestions.size(), clock.instant().truncatedTo(ChronoUnit.MICROS));
        } else {
            stateRepository.saveAndFlush(ReorderSnapshotStateEntity.builder().name(ReorderSnapshotStateEntity.DEFAULT_NAME).calculatedAt(calculatedAt)
                .salesWindowDays(settings.salesWindowDays()).defaultLeadTimeDays(settings.defaultLeadTimeDays()).safetyDays(settings.safetyDays())
                .coverDays(settings.coverDays()).skuCount(suggestions.size()).build());
        }
        suggestionRepository.deleteAllInBatch();
        suggestionRepository.saveAll(suggestions.stream().map(ReorderSnapshotAdapter::toEntity).toList());
        suggestionRepository.flush();
    }

    private static ReorderSuggestionEntity toEntity(StockReorderPolicy.Suggestion suggestion) {
        return ReorderSuggestionEntity.builder().skuId(suggestion.skuId()).availableQuantity(suggestion.availableQuantity())
            .netSoldQuantity(suggestion.netSoldQuantity()).effectiveDays(suggestion.effectiveDays()).daysOfCover(suggestion.daysOfCover())
            .leadTimeDays(suggestion.leadTimeDays()).leadTimeSource(suggestion.leadTimeSource()).incomingQuantity(suggestion.incomingQuantity())
            .reorderPointQuantity(suggestion.reorderPointQuantity()).recommendedQuantity(suggestion.recommendedQuantity())
            .recentSoldQuantity(suggestion.recentSoldQuantity()).previousSoldQuantity(suggestion.previousSoldQuantity())
            .status(suggestion.status()).statusRank(suggestion.status().ordinal())
            .uncertainties(suggestion.uncertainties().stream().sorted().map(Enum::name).collect(Collectors.joining(",")))
            .build();
    }
}
