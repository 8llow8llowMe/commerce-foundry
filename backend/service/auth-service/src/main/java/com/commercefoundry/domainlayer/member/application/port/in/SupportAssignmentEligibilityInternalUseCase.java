package com.commercefoundry.domainlayer.member.application.port.in;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.SupportAssignmentEligibilityInternalResponse;

public interface SupportAssignmentEligibilityInternalUseCase {

    SupportAssignmentEligibilityInternalResponse lookup(long memberId);
}
