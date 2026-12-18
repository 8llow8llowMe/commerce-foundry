package com.commercefoundry.domainlayer.fulfillmentevidence.application.service.processor;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.Candidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.ShipmentStatus;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.OverdueFulfillmentReviewInfo;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentOrderSourcePort;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentOrderSourcePort.OrderCandidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentShipmentSourcePort;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentShipmentSourcePort.ShipmentQueryResult;
import com.commercefoundry.domainlayer.fulfillmentevidence.domain.model.OverdueFulfillmentCandidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.domain.model.OverdueFulfillmentCandidatePage;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 출고 근거 원천(order 후보 · delivery 출고 관측) 조회 (#224). 다른 컨텍스트가 부르는 공개 진입은 {@link #readOverdueCandidates} 하나다.
 * 두 원천 비교({@link #compare} · {@link #readReviewCandidates})는 아직 부르는 기능이 없어 이 패키지 안(시험)에만 연다 — 쓰는 기능이 생기면 그때 진입을 정한다.
 */
@Component
@RequiredArgsConstructor
public class FulfillmentEvidenceComparisonProcessor {

    private final FulfillmentOrderSourcePort orders;
    private final FulfillmentShipmentSourcePort shipments;
    private final Clock clock;

    /** @throws com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException 두 원천 중 필요한 조회가 실패하거나 계약을 위반한 경우 */
    FulfillmentEvidenceInfo compare(FulfillmentEvidenceQuery query) {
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

    /**
     * 주문 원천 한 쪽만 읽는다 (#224 P1-3 운영 비서 미출고 스캔). 다른 컨텍스트 Facade 가 부르는 공개 진입이라 인자 · 반환이 JDK 타입 · domain 이다(H8).
     * 배송 원천은 부르지 않는다 — 원천 조건(PREPARING · 출고 시각 없음)만으로 판정하고, 쪽을 잇는 순회 · 중복 제거는 부른 쪽이 한다.
     * 원격 호출이라 DB 트랜잭션 안에서 부르면 실패한다(NEVER).
     *
     * @throws IllegalArgumentException 범위 · 상한이 원천 계약 밖이거나 컷오프가 지금보다 뒤인 경우(원천을 부르지 않는다)
     * @throws com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException 원천 실패 · 계약 위반
     */
    @Transactional(propagation = Propagation.NEVER)
    public OverdueFulfillmentCandidatePage readOverdueCandidates(Instant fromInclusive, Instant cutoffExclusive, int limit) {
        var query = new FulfillmentEvidenceQuery(fromInclusive, cutoffExclusive, limit);
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new IllegalArgumentException("승인 시각의 상한은 현재 시각을 넘을 수 없습니다.");
        }
        var page = orders.readCandidates(query);
        var candidates = page.candidates().stream()
            .map(row -> new OverdueFulfillmentCandidate(Long.parseLong(row.orderId()), row.approvedAt())).toList();
        var last = candidates.isEmpty() ? null : candidates.getLast().approvedAt();
        return new OverdueFulfillmentCandidatePage(candidates, last, page.truncated(), page.missingApprovalEvidence());
    }

    /** 지정한 승인 범위 한 쪽의 검토 후보. 검토 후보는 실제 미출고 확정을 뜻하지 않는다. */
    OverdueFulfillmentReviewInfo readReviewCandidates(FulfillmentEvidenceQuery query) {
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
