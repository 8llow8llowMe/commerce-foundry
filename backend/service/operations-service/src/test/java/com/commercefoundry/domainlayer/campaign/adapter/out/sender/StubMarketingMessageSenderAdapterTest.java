package com.commercefoundry.domainlayer.campaign.adapter.out.sender;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class StubMarketingMessageSenderAdapterTest {

    @Test
    @DisplayName("스텁 채널은 STUB_ACCEPTED로 답하고, 스텁 지표만 올린다. 로그에는 예약 아이디 · 시나리오만 있고 회원 아이디 · 대상 키는 없다")
    void stubIsDistinguishableAndLeaksNothing(CapturedOutput output) {
        var registry = new SimpleMeterRegistry();
        var delivery = MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, 987654321L, "sku:424242", Instant.parse("2026-11-29T03:00:00Z"), null);

        assertThat(new StubMarketingMessageSenderAdapter(registry).send(delivery)).isEqualTo(MarketingChannelResult.STUB_ACCEPTED);

        assertThat(registry.get(StubMarketingMessageSenderAdapter.METRIC).tag("scenario", "RESTOCK").counter().count()).isEqualTo(1.0);
        assertThat(output.getAll()).contains("STUB").contains("deliveryId=100").doesNotContain("987654321").doesNotContain("424242");
    }
}
