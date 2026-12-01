package com.commercefoundry.domainlayer.member.application.service;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.SupportAssignmentEligibilityInternalResponse;
import com.commercefoundry.domainlayer.member.adapter.in.internal.presenter.SupportAssignmentEligibilityInternalPresenter;
import com.commercefoundry.domainlayer.member.application.port.in.SupportAssignmentEligibilityInternalUseCase;
import com.commercefoundry.domainlayer.member.application.service.processor.SupportAssignmentEligibilityProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SupportAssignmentEligibilityInternalFacade implements SupportAssignmentEligibilityInternalUseCase {

    private final SupportAssignmentEligibilityProcessor processor;
    private final SupportAssignmentEligibilityInternalPresenter presenter;

    @Override
    public SupportAssignmentEligibilityInternalResponse lookup(long memberId) {
        return presenter.toResponse(processor.isEligible(memberId));
    }
}
