package com.commercefoundry.domainlayer.operationsassistant.application.port.in;

import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantFindingExplanationResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantFindingExplanationSubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingExplanationSubmitCommand;
import com.commercefoundry.security.principal.MemberPrincipal;

/** 현재 요청자의 탐지 결과 설명을 접수하고 읽는다. */
public interface AssistantFindingExplanationAdminUseCase {

    AssistantFindingExplanationSubmitResponse submit(MemberPrincipal principal, AssistantFindingExplanationSubmitCommand command);

    AssistantFindingExplanationResponse get(MemberPrincipal principal, String explanationId);
}
