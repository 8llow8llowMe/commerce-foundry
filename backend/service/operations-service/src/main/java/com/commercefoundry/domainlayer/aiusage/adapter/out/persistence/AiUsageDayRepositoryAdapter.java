package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence;

import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.repository.AiUsageDayRepository;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageDayRepositoryPort;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiCost;
import java.time.Instant;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class AiUsageDayRepositoryAdapter implements AiUsageDayRepositoryPort {

    private final AiUsageDayRepository repository;

    @Override
    public boolean reserve(LocalDate budgetDate, String feature, long estimateMicros, long limitMicros, Instant now) {
        repository.openIfAbsent(budgetDate, feature, limitMicros, AiCost.CURRENCY, now);
        return repository.reserve(budgetDate, feature, estimateMicros, now) == 1;
    }

    @Override
    public void settle(LocalDate budgetDate, String feature, long estimateMicros, long actualMicros, Instant now) {
        if (repository.settle(budgetDate, feature, estimateMicros, actualMicros, now) != 1) {
            throw new IllegalStateException("정산할 일 예산 카운터 또는 예약액이 없습니다.");
        }
    }
}
