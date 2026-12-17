package com.commercefoundry.domainlayer.member.application.port.in;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.OperatorNotificationRecipientInternalResponse;

public interface OperatorNotificationRecipientInternalUseCase {

    OperatorNotificationRecipientInternalResponse list(String authority, long afterId, int size);
}
