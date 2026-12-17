package com.commercefoundry.domainlayer.member.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.OperatorNotificationRecipientInternalResponse;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class OperatorNotificationRecipientInternalPresenter {

    public OperatorNotificationRecipientInternalResponse toResponse(List<Long> memberIds) {
        return new OperatorNotificationRecipientInternalResponse(memberIds.stream().map(String::valueOf).toList());
    }
}
