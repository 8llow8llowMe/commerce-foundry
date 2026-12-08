package com.commercefoundry.domainlayer.campaign.application.service.processor;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery.Cursor;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage.Item;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryHistoryQueryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MarketingDeliveryHistoryProcessor {

    private final MarketingDeliveryHistoryQueryPort history;

    public MarketingDeliveryHistoryPage read(MarketingDeliveryHistoryQuery query) {
        var rows = history.findHistory(query);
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
