package com.commercefoundry.domainlayer.campaign.application.info;

import java.util.Map;

/** 예약 페이지와 같은 스냅숏에서 관측한 자동 작업 상태. 예약 ID가 맵에 없으면 작업 상태를 확정할 수 없다. */
public record MarketingDeliveryHistoryWithExecution(MarketingDeliveryHistoryPage page, Map<Long, ExecutionStatus> executionByDeliveryId) {

    public MarketingDeliveryHistoryWithExecution {
        executionByDeliveryId = Map.copyOf(executionByDeliveryId);
    }

    public enum ExecutionStatus {
        QUEUED,
        RETRY_WAITING,
        RUNNING,
        FAILED,
        SUCCEEDED,
        CANCELLED
    }
}
