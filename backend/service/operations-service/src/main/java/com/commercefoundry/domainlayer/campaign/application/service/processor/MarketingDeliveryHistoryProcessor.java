package com.commercefoundry.domainlayer.campaign.application.service.processor;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery.Cursor;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage.Item;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryHistoryQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.MarketingDeliveryHistoryQueryResult;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class MarketingDeliveryHistoryProcessor {

    private final MarketingDeliveryHistoryQueryPort history;

    public MarketingDeliveryHistoryPage read(MarketingDeliveryHistoryQuery query) {
        return toPage(query, history.findHistory(query));
    }

    /** 한 캠페인에 귀속된 예약만 읽는다. 캠페인이 있는지는 호출자가 먼저 확인한다. */
    @Transactional(readOnly = true)
    public MarketingDeliveryHistoryPage readOfCampaign(long campaignId, MarketingDeliveryHistoryQuery query) {
        return toPage(query, history.findHistoryOfCampaign(campaignId, query));
    }

    private static MarketingDeliveryHistoryPage toPage(MarketingDeliveryHistoryQuery query, List<MarketingDeliveryHistoryQueryResult> rows) {
        var items = rows.stream().limit(query.size())
            .map(row -> new Item(row.deliveryId(), row.scenario(), row.createdAt(), row.scheduledAt(), row.status(), row.finishedAt()))
            .toList();
        if (rows.size() <= query.size()) {
            return new MarketingDeliveryHistoryPage(items, null);
        }
        var last = items.getLast();
        return new MarketingDeliveryHistoryPage(items, new Cursor(last.createdAt(), last.deliveryId()));
    }
}
