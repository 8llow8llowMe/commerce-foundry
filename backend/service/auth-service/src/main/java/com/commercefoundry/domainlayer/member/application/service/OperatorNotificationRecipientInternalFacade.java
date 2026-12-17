package com.commercefoundry.domainlayer.member.application.service;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.OperatorNotificationRecipientInternalResponse;
import com.commercefoundry.domainlayer.member.adapter.in.internal.presenter.OperatorNotificationRecipientInternalPresenter;
import com.commercefoundry.domainlayer.member.application.port.in.OperatorNotificationRecipientInternalUseCase;
import com.commercefoundry.domainlayer.member.application.service.processor.OperatorNotificationRecipientQueryProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OperatorNotificationRecipientInternalFacade implements OperatorNotificationRecipientInternalUseCase {

    private final OperatorNotificationRecipientQueryProcessor operatorNotificationRecipientQueryProcessor;
    private final OperatorNotificationRecipientInternalPresenter operatorNotificationRecipientInternalPresenter;

    @Override
    @Transactional(readOnly = true)
    public OperatorNotificationRecipientInternalResponse list(String authority, long afterId, int size) {
        return operatorNotificationRecipientInternalPresenter.toResponse(operatorNotificationRecipientQueryProcessor.findIds(authority, afterId, size));
    }
}
