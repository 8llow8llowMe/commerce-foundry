package com.commercefoundry.domainlayer.fulfillmentevidence.application.info;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.Candidate;
import java.util.List;

/** 한 페이지에서 저장 송장이 관측되지 않은 검토 후보와 주문 반영 미확인 송장을 구분한다. */
public record OverdueFulfillmentReviewInfo(
    List<Candidate> reviewCandidates, List<Candidate> awaitingOrderSync, boolean truncated, boolean missingApprovalEvidence
) {

    public OverdueFulfillmentReviewInfo {
        reviewCandidates = List.copyOf(reviewCandidates);
        awaitingOrderSync = List.copyOf(awaitingOrderSync);
    }

    /** 지정한 범위의 검토 후보가 없다고 보고할 수 있는지 나타낸다. 주문 반영 미확인은 별도 근거로 남는다. */
    public boolean canReportEmptyReview() {
        return reviewCandidates.isEmpty() && !truncated && !missingApprovalEvidence;
    }
}
