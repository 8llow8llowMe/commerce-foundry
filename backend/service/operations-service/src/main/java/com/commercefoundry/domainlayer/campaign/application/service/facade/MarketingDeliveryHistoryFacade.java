package com.commercefoundry.domainlayer.campaign.application.service.facade;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingDeliveryHistoryUseCase;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryHistoryProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MarketingDeliveryHistoryFacade implements MarketingDeliveryHistoryUseCase {

    private final MarketingDeliveryHistoryProcessor history;

    /** 호출자가 발송 결과를 쓰는 중이어도 독립 트랜잭션에서 커밋된 상태를 관측한다. */
    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public MarketingDeliveryHistoryPage read(MarketingDeliveryHistoryQuery query) {
        return history.read(query);
    }
}
