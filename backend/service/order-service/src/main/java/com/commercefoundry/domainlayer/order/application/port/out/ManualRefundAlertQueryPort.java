package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.application.port.out.query.ManualRefundAlertQueryResult;
import java.util.List;

public interface ManualRefundAlertQueryPort {

    List<ManualRefundAlertQueryResult> summarize();
}
