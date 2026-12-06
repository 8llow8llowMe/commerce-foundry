package com.commercefoundry.domainlayer.fulfillmentevidence.application.service;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.Candidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.in.FulfillmentEvidenceComparisonUseCase;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class OverdueFulfillmentAlertPlanningFacade {

    private static final String SOURCE_TYPE = "FULFILLMENT_REVIEW";
    private static final String TITLE = "저장 송장이 확인되지 않아 출고 근거 검토가 필요합니다.";

    private final FulfillmentEvidenceComparisonUseCase comparison;

    /**
     * 호출자가 권한을 확인한 단일 수신자에 대해 조회 한 페이지의 알림 요청 후보를 준비한다.
     * 출처 키는 주문별로 일정하며, 발행 기록이나 여러 수신자에 대한 저장 키는 이 계획이 관리하지 않는다.
     *
     * @throws FulfillmentEvidenceSourceException 필요한 주문 또는 배송 원천을 확인할 수 없는 경우
     */
    public Plan plan(FulfillmentEvidenceQuery query, long recipientMemberId) {
        if (recipientMemberId <= 0) {
            throw new IllegalArgumentException("수신자 식별자는 양수여야 합니다.");
        }
        var review = comparison.readReviewCandidates(query);
        if (review.truncated() || review.missingApprovalEvidence()) {
            return new Plan(List.of(), review.reviewCandidates(), review.awaitingOrderSync(),
                review.truncated(), review.missingApprovalEvidence());
        }
        var requests = review.reviewCandidates().stream()
            .map(candidate -> new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.INFO, TITLE, null,
                recipientMemberId, SOURCE_TYPE, Long.parseLong(candidate.orderId())))
            .toList();
        return new Plan(requests, List.of(), review.awaitingOrderSync(), false, false);
    }

    public record Plan(
        List<NotificationRequest> requests, List<Candidate> withheldReviewCandidates, List<Candidate> awaitingOrderSync,
        boolean truncated, boolean missingApprovalEvidence
    ) {

        public Plan {
            requests = List.copyOf(requests);
            withheldReviewCandidates = List.copyOf(withheldReviewCandidates);
            awaitingOrderSync = List.copyOf(awaitingOrderSync);
        }
    }
}
