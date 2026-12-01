package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundScanCursor;

public interface ManualRefundCandidatePort {

    ManualRefundCandidatePage readPage(ManualRefundScanCursor cursor);
}
