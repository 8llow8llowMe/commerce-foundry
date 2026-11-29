package com.commercefoundry.domainlayer.notification.adapter.out.client;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.RefundRecordingObservationClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.support.RefundRecordingObservationInternalResponseSupport;
import com.commercefoundry.domainlayer.notification.application.port.out.RefundRecordingObservationPort;
import com.commercefoundry.domainlayer.notification.application.port.out.query.RefundRecordingObservationQueryResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RefundRecordingObservationAdapter implements RefundRecordingObservationPort {

    private final RefundRecordingObservationClient client;
    private final RefundRecordingObservationInternalResponseSupport support;

    @Override
    public RefundRecordingObservationQueryResult observe() {
        return support.observe(client);
    }
}
