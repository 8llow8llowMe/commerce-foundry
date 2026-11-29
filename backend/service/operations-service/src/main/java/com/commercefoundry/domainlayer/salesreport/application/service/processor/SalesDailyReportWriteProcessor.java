package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesDailyReportRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 하루치 매출 요약을 짧은 트랜잭션 하나로 교체한다. 작업 핸들러({@link SalesDailyAggregateJobProcessor})는 트랜잭션 밖에서 원천을 읽고 날짜마다 이것을 부른다 —
 * 한 날짜의 실패가 앞서 끝낸 날짜를 되돌리지 않고, 원천 호출 동안 DB 커넥션을 쥐지 않는다.
 */
@Component
@RequiredArgsConstructor
public class SalesDailyReportWriteProcessor {

    private final SalesDailyReportRepositoryPort repository;

    @Transactional
    public void replace(SalesDailyReport report) {
        repository.replace(report);
    }
}
