package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess;

/** 커밋된 요청자가 활성 운영자이며 현재 REPORT_READ를 가지고 있는지 확인한다. */
public interface AssistantSalesQuestionExecutionAccessPort {

    AssistantSalesQuestionExecutionAccess checkReportRead(long requesterId);
}
