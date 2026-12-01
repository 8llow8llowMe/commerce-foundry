package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.out.SupportAssignmentEligibilityPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 별도 auth 조회가 끝난 뒤에만 Facade가 쓰기 트랜잭션을 시작한다. */
@Component
@RequiredArgsConstructor
public class ConversationAssignmentEligibilityProcessor {

    private final SupportAssignmentEligibilityPort eligibility;

    public void requireEligible(long memberId) {
        if (!eligibility.isEligible(memberId)) {
            throw new ConversationException(ConversationErrorCode.ASSIGNEE_INELIGIBLE);
        }
    }
}
