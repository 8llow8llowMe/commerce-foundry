package com.commercefoundry.domainlayer.operationsassistant.application.port.in;

import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesInquiryResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesInquirySubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesInquirySubmitCommand;
import com.commercefoundry.security.principal.MemberPrincipal;

/** 현재 요청자의 매출 문장 문의를 접수하고 읽는다. */
public interface AssistantSalesInquiryAdminUseCase {

    AssistantSalesInquirySubmitResponse submit(MemberPrincipal principal, AssistantSalesInquirySubmitCommand command);

    AssistantSalesInquiryResponse get(MemberPrincipal principal, String inquiryId);
}
