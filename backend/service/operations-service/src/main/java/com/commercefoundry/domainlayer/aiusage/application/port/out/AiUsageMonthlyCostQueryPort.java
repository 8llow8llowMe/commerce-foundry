package com.commercefoundry.domainlayer.aiusage.application.port.out;

import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageMonthlyCostQueryResult;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;

public interface AiUsageMonthlyCostQueryPort {

    /**
     * 예약 시 저장한 월(YYYY-MM)의 보존된 support-faq 원장을 집계한다.
     * 호출과 정산의 관측 기준 asOf는 제외 경계다. 관측된 원장이 없으면 빈 목록이다.
     */
    List<AiUsageMonthlyCostQueryResult> readSupportFaq(YearMonth period, Instant asOf);
}
