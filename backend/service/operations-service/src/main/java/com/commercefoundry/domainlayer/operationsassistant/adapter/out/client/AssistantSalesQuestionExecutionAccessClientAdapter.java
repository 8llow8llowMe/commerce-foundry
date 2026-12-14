package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.AssistantSalesQuestionExecutionAccessClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.AssistantSalesQuestionExecutionAccessInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AssistantSalesQuestionExecutionAccessClientAdapter implements AssistantSalesQuestionExecutionAccessPort {

    private final AssistantSalesQuestionExecutionAccessClient client;
    private final AssistantSalesQuestionExecutionAccessInternalResponseSupport responses;

    @Override
    public AssistantSalesQuestionExecutionAccess checkReportRead(long requesterId) {
        return responses.lookup(client, requesterId);
    }
}
