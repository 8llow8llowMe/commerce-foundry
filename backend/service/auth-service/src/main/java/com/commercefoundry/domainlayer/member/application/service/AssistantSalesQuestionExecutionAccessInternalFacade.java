package com.commercefoundry.domainlayer.member.application.service;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.AssistantSalesQuestionExecutionAccessInternalResponse;
import com.commercefoundry.domainlayer.member.adapter.in.internal.presenter.AssistantSalesQuestionExecutionAccessInternalPresenter;
import com.commercefoundry.domainlayer.member.application.port.in.AssistantSalesQuestionExecutionAccessInternalUseCase;
import com.commercefoundry.domainlayer.member.application.service.processor.AssistantSalesQuestionExecutionAccessProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AssistantSalesQuestionExecutionAccessInternalFacade implements AssistantSalesQuestionExecutionAccessInternalUseCase {

    private final AssistantSalesQuestionExecutionAccessProcessor processor;
    private final AssistantSalesQuestionExecutionAccessInternalPresenter presenter;

    @Override
    public AssistantSalesQuestionExecutionAccessInternalResponse lookup(long memberId) {
        return presenter.toResponse(processor.hasReportRead(memberId));
    }
}
