package com.commercefoundry.domainlayer.campaign.adapter.out.sender;

import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingMessageSenderPort;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 스텁 발송 채널 (#230 PR-C1) — <b>고객에게 아무것도 보내지 않는다</b>. 받았다는 기록만 남긴다: 지표 {@code marketing.delivery.stub.accepted}(시나리오 태그)와
 * 발송 예약 아이디 · 시나리오만 담은 로그. 회원 아이디 · 연락처 · 문구는 로그에 싣지 않는다. 실제 채널은 C3 에서 이 어댑터를 바꾼다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StubMarketingMessageSenderAdapter implements MarketingMessageSenderPort {

    static final String METRIC = "marketing.delivery.stub.accepted";

    private final MeterRegistry meterRegistry;

    @Override
    public MarketingChannelResult send(MarketingDelivery delivery) {
        meterRegistry.counter(METRIC, "scenario", delivery.scenario().name()).increment();
        log.info("marketing delivery accepted by STUB channel (not sent). deliveryId={}, scenario={}", delivery.id(), delivery.scenario());
        return MarketingChannelResult.STUB_ACCEPTED;
    }
}
