package com.commercefoundry.domainlayer.member.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.AssistantSalesQuestionExecutionAccessInternalResponse;
import org.springframework.stereotype.Component;

@Component
public class AssistantSalesQuestionExecutionAccessInternalPresenter {

    public AssistantSalesQuestionExecutionAccessInternalResponse toResponse(boolean allowed) {
        return new AssistantSalesQuestionExecutionAccessInternalResponse(allowed);
    }
}
