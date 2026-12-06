package com.commercefoundry.domainlayer.reorderexplanation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobRepository;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.feign.ReorderExplanationSnapshotClient;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationRegistrationPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.security.support.TestServiceTokens;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

// AI를 켜도 재주문 설명의 별도 기능 스위치를 생략하면 신규 요청은 닫혀 있어야 한다.
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:reorder-request-disabled;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "ai.enabled=true",
    "ai.provider=anthropic",
    "ai.api-key=synthetic-unused",
    "ai.openai.api-key=synthetic-unused",
    "ai.openai.model=test-small",
    "ai.features.reorder-explanation.provider=openai",
    "operations.ai.pricing.providers.openai.models.test-small.input=2",
    "operations.ai.pricing.providers.openai.models.test-small.output=10",
    "operations.ai.pricing.providers.openai.models.test-small.cache-write=2.5",
    "operations.ai.pricing.providers.openai.models.test-small.cache-read=0.2"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ReorderExplanationRequestDisabledTest {

    @Autowired private MockMvcTester mvc;
    @Autowired private JobRepository jobs;
    @Autowired private OutboxRepository outbox;
    @Autowired private ReorderExplanationInputPort inputs;
    @Autowired private ReorderExplanationRegistrationPort receipts;
    @MockitoBean(enforceOverride = true) private ReorderExplanationSnapshotClient snapshots;
    @MockitoBean(enforceOverride = true) private AiClient ai;

    @Test
    void reorderExplanationStaysOffByDefaultWhenAiIsEnabled() {
        var key = new Key(34, Instant.parse("2026-11-29T00:00:00.123456Z"), "v1");
        var response = mvc.post().uri("/internal/v1/reorder-explanations")
            .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("product-service", "operations-service"))
            .contentType(MediaType.APPLICATION_JSON).content("""
                {"skuId":34,"calculatedAt":"2026-11-29T00:00:00.123456Z","requestedByMemberId":825}
                """).exchange();

        assertThat(response).hasStatus(503).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(response).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("REORDER_EXPLANATION_501");
        assertThat(response).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(inputs.find(key)).isEmpty();
        assertThat(receipts.find(key)).isEmpty();
        assertThat(jobs.count()).isZero();
        assertThat(outbox.count()).isZero();
        verifyNoInteractions(snapshots, ai);
    }
}
