package com.commercefoundry.domainlayer.notification.adapter.out.client;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.PaymentRestorationObservationClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.support.PaymentRestorationObservationInternalResponseSupport;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentRestorationObservationPort;
import com.commercefoundry.domainlayer.notification.application.port.out.query.PaymentRestorationObservationQueryResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PaymentRestorationObservationAdapter implements PaymentRestorationObservationPort {
    private final PaymentRestorationObservationClient client;
    private final PaymentRestorationObservationInternalResponseSupport support;

    @Override
    public PaymentRestorationObservationQueryResult observe() {
        return support.observe(client);
    }
}
