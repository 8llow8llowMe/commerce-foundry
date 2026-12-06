package com.commercefoundry.domainlayer.fulfillmentevidence.application.info;

import java.time.Instant;
import java.util.List;

/** 두 원천의 독립된 조회 결과를 대조한 근거. 실제 택배사 인계나 출고 기한은 별도로 확인한다. */
public record FulfillmentEvidenceInfo(List<Candidate> candidates, boolean truncated, boolean missingApprovalEvidence) {

    public FulfillmentEvidenceInfo {
        candidates = List.copyOf(candidates);
    }

    public record Candidate(String orderId, Instant approvedAt, ShipmentStatus shipmentStatus, Instant storedShippedAt) {
    }

    public enum ShipmentStatus {
        NO_STORED_SHIPMENT,
        ORDER_SYNC_UNCONFIRMED,
        ORDER_SYNC_CONFIRMED
    }
}
