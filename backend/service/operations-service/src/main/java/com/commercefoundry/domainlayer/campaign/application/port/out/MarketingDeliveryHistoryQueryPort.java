package com.commercefoundry.domainlayer.campaign.application.port.out;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.MarketingDeliveryHistoryQueryResult;
import java.util.List;

/** 예약 원장에서 이력 목록에 필요한 칼럼만 읽는다. */
public interface MarketingDeliveryHistoryQueryPort {

    /** 생성 시각·예약 ID 내림차순으로 다음 페이지 확인용 한 건까지 읽는다. */
    List<MarketingDeliveryHistoryQueryResult> findHistory(MarketingDeliveryHistoryQuery query);
}
