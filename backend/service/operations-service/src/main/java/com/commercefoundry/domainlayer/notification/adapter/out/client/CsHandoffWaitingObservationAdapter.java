package com.commercefoundry.domainlayer.notification.adapter.out.client;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.CsHandoffWaitingObservationClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.support.CsHandoffWaitingObservationInternalResponseSupport;
import com.commercefoundry.domainlayer.notification.application.port.out.CsHandoffWaitingObservationPort;
import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffWaitingPage;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CsHandoffWaitingObservationAdapter implements CsHandoffWaitingObservationPort {
    private final CsHandoffWaitingObservationClient client;
    private final CsHandoffWaitingObservationInternalResponseSupport support;

    @Override
    public CsHandoffWaitingPage observe(int minWaitMinutes, int size, CsHandoffWaitingPage.Cursor after) {
        support.requireRequest(minWaitMinutes, size);
        Instant afterRequestedAt = after == null ? null : after.handoffRequestedAt();
        String afterConversationId = after == null ? null : Long.toString(after.conversationId());
        return support.toPage(support.call(() -> client.observe(minWaitMinutes, size, afterRequestedAt, afterConversationId)), size, after);
    }
}
