package com.commercefoundry.domainlayer.fulfillmentevidence.application.service.processor;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.Candidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.ShipmentStatus;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.OverdueFulfillmentReviewInfo;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.in.FulfillmentEvidenceComparisonUseCase;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentOrderSourcePort;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentOrderSourcePort.OrderCandidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentShipmentSourcePort;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentShipmentSourcePort.ShipmentQueryResult;
import java.time.Clock;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class FulfillmentEvidenceComparisonProcessor implements FulfillmentEvidenceComparisonUseCase {

    private final FulfillmentOrderSourcePort orders;
    private final FulfillmentShipmentSourcePort shipments;
    private final Clock clock;

    @Override
    public FulfillmentEvidenceInfo compare(FulfillmentEvidenceQuery query) {
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new IllegalArgumentException("승인 시각의 상한은 현재 시각을 넘을 수 없습니다.");
        }

        var page = orders.readCandidates(query);
        if (page.candidates().isEmpty()) {
            return new FulfillmentEvidenceInfo(List.of(), page.truncated(), page.missingApprovalEvidence());
        }

        var ids = page.candidates().stream().map(OrderCandidate::orderId).toList();
        var observations = shipments.readShipments(ids);
        var compared = page.candidates().stream().map(order -> compare(order, observations.get(order.orderId()))).toList();
        return new FulfillmentEvidenceInfo(compared, page.truncated(), page.missingApprovalEvidence());
    }

    @Override
    public OverdueFulfillmentReviewInfo readReviewCandidates(FulfillmentEvidenceQuery query) {
        var evidence = compare(query);
        var reviewCandidates = evidence.candidates().stream()
            .filter(row -> row.shipmentStatus() == ShipmentStatus.NO_STORED_SHIPMENT).toList();
        var awaitingOrderSync = evidence.candidates().stream()
            .filter(row -> row.shipmentStatus() == ShipmentStatus.ORDER_SYNC_UNCONFIRMED).toList();
        return new OverdueFulfillmentReviewInfo(
            reviewCandidates, awaitingOrderSync, evidence.truncated(), evidence.missingApprovalEvidence());
    }

    private static Candidate compare(OrderCandidate order, ShipmentQueryResult shipment) {
        if (shipment == null) {
            return new Candidate(order.orderId(), order.approvedAt(), ShipmentStatus.NO_STORED_SHIPMENT, null);
        }

        var status = shipment.orderSynced() ? ShipmentStatus.ORDER_SYNC_CONFIRMED : ShipmentStatus.ORDER_SYNC_UNCONFIRMED;
        return new Candidate(order.orderId(), order.approvedAt(), status, shipment.shippedAt());
    }
}
