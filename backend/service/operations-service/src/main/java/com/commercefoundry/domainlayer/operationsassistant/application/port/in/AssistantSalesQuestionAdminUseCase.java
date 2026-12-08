package com.commercefoundry.domainlayer.operationsassistant.application.port.in;

import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionResponse;
import com.commercefoundry.security.principal.MemberPrincipal;

/** 현재 요청자의 순매출 질문을 읽는다. */
public interface AssistantSalesQuestionAdminUseCase {

    AssistantSalesQuestionResponse get(MemberPrincipal principal, String questionId);
}
