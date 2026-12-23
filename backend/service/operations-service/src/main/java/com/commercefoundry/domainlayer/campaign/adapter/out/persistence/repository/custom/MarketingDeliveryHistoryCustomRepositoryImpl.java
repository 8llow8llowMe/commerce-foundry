package com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity.QMarketingDeliveryEntity.marketingDeliveryEntity;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryHistoryQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.MarketingDeliveryHistoryQueryResult;
import com.querydsl.core.types.Projections;
import com.querydsl.jpa.impl.JPAQuery;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class MarketingDeliveryHistoryCustomRepositoryImpl implements MarketingDeliveryHistoryQueryPort {

    private final JPAQueryFactory queries;

    @Override
    public List<MarketingDeliveryHistoryQueryResult> findHistory(MarketingDeliveryHistoryQuery query) {
        return select(query).fetch();
    }

    @Override
    public List<MarketingDeliveryHistoryQueryResult> findHistoryOfCampaign(long campaignId, MarketingDeliveryHistoryQuery query) {
        var row = marketingDeliveryEntity;
        var selection = select(query).where(row.campaignId.eq(campaignId));
        if (query.after() != null) {
            // 결과는 바뀌지 않는다. 인덱스를 커서 시각부터 읽게 한다 — 없으면 뒤 페이지일수록 이미 지난 항목을 다시 훑는다
            selection.where(row.createdAt.loe(query.after().createdAt()));
        }
        return selection.fetch();
    }

    private JPAQuery<MarketingDeliveryHistoryQueryResult> select(MarketingDeliveryHistoryQuery query) {
        var row = marketingDeliveryEntity;
        var selection = queries.select(Projections.constructor(MarketingDeliveryHistoryQueryResult.class,
                row.id, row.scenario, row.createdAt, row.scheduledAt, row.status, row.finishedAt))
            .from(row)
            .where(row.createdAt.goe(query.createdFromInclusive()), row.createdAt.lt(query.createdToExclusive()));
        if (query.status() != null) {
            selection.where(row.status.eq(query.status()));
        }
        var after = query.after();
        if (after != null) {
            selection.where(row.createdAt.lt(after.createdAt())
                .or(row.createdAt.eq(after.createdAt()).and(row.id.lt(after.deliveryId()))));
        }
        return selection.orderBy(row.createdAt.desc(), row.id.desc()).limit(query.size() + 1L);
    }
}
