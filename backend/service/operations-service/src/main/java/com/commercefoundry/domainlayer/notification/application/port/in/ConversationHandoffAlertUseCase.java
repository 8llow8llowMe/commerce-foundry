package com.commercefoundry.domainlayer.notification.application.port.in;

import com.commercefoundry.domainlayer.notification.application.command.ConversationHandoffAlertCommand;

/** 상담원 이관 요청을 받아 운영자에게 CS 이관 알림을 남긴다 (#471-B2). */
public interface ConversationHandoffAlertUseCase {
    void receive(ConversationHandoffAlertCommand command);
}
