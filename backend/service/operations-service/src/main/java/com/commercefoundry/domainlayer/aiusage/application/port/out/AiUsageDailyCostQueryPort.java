package com.commercefoundry.domainlayer.aiusage.application.port.out;

import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageDailyCostQueryResult;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public interface AiUsageDailyCostQueryPort {

    /**
     * 예산 시간대의 호출일 [from, to)에 해당하는 support-faq 원장을 집계한다.
     * 호출과 정산의 관측 기준 asOf는 제외 경계다.
     */
    List<AiUsageDailyCostQueryResult> readSupportFaq(LocalDate from, LocalDate to, Instant asOf);
}
