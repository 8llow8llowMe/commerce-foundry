package com.commercefoundry.domainlayer.fulfillmentevidence.application.port.in;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo;

public interface FulfillmentEvidenceComparisonUseCase {

    /** @throws FulfillmentEvidenceSourceException 두 원천 중 필요한 조회가 실패하거나 계약을 위반한 경우 */
    FulfillmentEvidenceInfo compare(FulfillmentEvidenceQuery query);
}
