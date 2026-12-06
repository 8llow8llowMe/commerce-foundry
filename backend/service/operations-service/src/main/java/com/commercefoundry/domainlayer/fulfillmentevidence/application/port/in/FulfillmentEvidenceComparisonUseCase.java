package com.commercefoundry.domainlayer.fulfillmentevidence.application.port.in;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.OverdueFulfillmentReviewInfo;

public interface FulfillmentEvidenceComparisonUseCase {

    /** @throws FulfillmentEvidenceSourceException 두 원천 중 필요한 조회가 실패하거나 계약을 위반한 경우 */
    FulfillmentEvidenceInfo compare(FulfillmentEvidenceQuery query);

    /**
     * 호출자가 지정한 승인 범위의 한 페이지로 검토 후보를 조회한다. 검토 후보는 실제 미출고 확정을 의미하지 않는다.
     *
     * @throws FulfillmentEvidenceSourceException 필요한 원천 조회가 실패하거나 계약을 위반한 경우
     */
    OverdueFulfillmentReviewInfo readReviewCandidates(FulfillmentEvidenceQuery query);
}
