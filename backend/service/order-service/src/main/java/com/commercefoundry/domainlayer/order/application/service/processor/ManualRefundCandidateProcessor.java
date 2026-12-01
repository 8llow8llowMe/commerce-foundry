package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundCandidatePort;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundScanCursor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ManualRefundCandidateProcessor {

    private final ManualRefundCandidatePort candidates;

    public ManualRefundCandidatePage readPage(ManualRefundScanCursor cursor) {
        return candidates.readPage(cursor);
    }
}
