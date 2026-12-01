package com.commercefoundry.domainlayer.member.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.SupportAssignmentEligibilityInternalResponse;
import org.springframework.stereotype.Component;

@Component
public class SupportAssignmentEligibilityInternalPresenter {

    public SupportAssignmentEligibilityInternalResponse toResponse(boolean eligible) {
        return new SupportAssignmentEligibilityInternalResponse(eligible);
    }
}
