package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.port.out.StockReorderExplanationJobPort;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StockReorderExplanationRequestProcessor {

    private final StockReorderExplanationJobPort jobs;

    public long register(long skuId, Instant calculatedAt, long requestedByMemberId) {
        return jobs.register(skuId, calculatedAt, requestedByMemberId);
    }
}
