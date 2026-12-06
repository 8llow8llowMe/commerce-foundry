package com.commercefoundry.domainlayer.aiusage.application.service.processor;

import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageMonthRepositoryPort;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageMonthlyBudget;
import java.time.YearMonth;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 전체 AI 기능의 월 예산 카운터를 조회하는 서비스 내부 진입점이다. */
@Service
@RequiredArgsConstructor
public class AiUsageMonthlyBudgetReadProcessor {

    private final AiUsageMonthRepositoryPort months;

    /** 예약 월에 저장된 현재 카운터를 조회한다. 조회 트랜잭션에서 월 행이 보이지 않으면 빈 결과다. */
    @Transactional(readOnly = true)
    public Optional<AiUsageMonthlyBudget> read(YearMonth period) {
        String storedPeriod = Objects.requireNonNull(period, "period").toString();
        if (storedPeriod.length() != 7) {
            throw new IllegalArgumentException("예산 조회 월은 YYYY-MM 형식이어야 합니다.");
        }

        return months.find(storedPeriod).map(month -> new AiUsageMonthlyBudget(
            period, month.settledMicros(), month.limitMicrosSnapshot(), month.reservedMicros()
        ));
    }
}
