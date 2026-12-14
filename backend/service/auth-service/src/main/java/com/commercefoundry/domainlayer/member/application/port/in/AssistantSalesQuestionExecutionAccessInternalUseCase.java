package com.commercefoundry.domainlayer.member.application.port.in;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.AssistantSalesQuestionExecutionAccessInternalResponse;

public interface AssistantSalesQuestionExecutionAccessInternalUseCase {

    AssistantSalesQuestionExecutionAccessInternalResponse lookup(long memberId);
}
