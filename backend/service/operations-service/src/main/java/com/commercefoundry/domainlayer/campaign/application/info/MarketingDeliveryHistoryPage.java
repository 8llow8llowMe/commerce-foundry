package com.commercefoundry.domainlayer.campaign.application.info;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery.Cursor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import java.time.Instant;
import java.util.List;

/** 저장된 예약 상태의 한 페이지. 페이지마다 조회 시점에 커밋된 상태를 읽는다. */
public record MarketingDeliveryHistoryPage(List<Item> items, Cursor next) {

    public MarketingDeliveryHistoryPage {
        items = List.copyOf(items);
    }

    /** 종료 시각은 자동 실행을 닫거나 확정 응답을 기록한 시각이다. */
    public record Item(
        long deliveryId, MarketingScenario scenario, Instant createdAt, Instant scheduledAt, MarketingDeliveryStatus status, Instant finishedAt
    ) {}
}
