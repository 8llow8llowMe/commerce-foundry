package com.commercefoundry.domainlayer.campaign.application.port.out;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.MarketingDeliveryHistoryQueryResult;
import java.util.List;

/** 예약 원장에서 이력 목록에 필요한 칼럼만 읽는다. */
public interface MarketingDeliveryHistoryQueryPort {

    /** 생성 시각·예약 ID 내림차순으로 다음 페이지 확인용 한 건까지 읽는다. */
    List<MarketingDeliveryHistoryQueryResult> findHistory(MarketingDeliveryHistoryQuery query);

    /**
     * {@link #findHistory} 와 같은 순서 · 건수로 한 캠페인에 귀속된 예약만 읽는다. 귀속이 없는(null) 예약은 나오지 않는다.
     * 캠페인은 조건 객체의 선택 칸이 아니라 primitive 인자다 — 빠뜨려 전체 이력을 읽는 호출이 컴파일되지 않는다.
     */
    List<MarketingDeliveryHistoryQueryResult> findHistoryOfCampaign(long campaignId, MarketingDeliveryHistoryQuery query);
}
