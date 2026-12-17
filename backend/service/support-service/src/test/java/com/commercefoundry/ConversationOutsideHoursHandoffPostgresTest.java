package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.HANDOFF_REQUESTED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.out.event.ConversationHandoffRequestedMessage;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.jayway.jsonpath.JsonPath;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 영업시간 밖 이관 (#471) — 안내는 응답 계산값일 뿐, 이관 전이 · 처리 이력 · 운영자 알림 outbox 는 영업시간 안과 똑같이 한 번씩 남는다.
 * 일정은 합성 값(UTC 수요일 09:00-18:00)이다 — 실제 쇼핑몰 영업시간이 아니다.
 */
@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "support.ai.enabled=false", "ai.enabled=false", "support.stream.relay.enabled=false",
    "store.support.business-hours.enabled=true", "store.support.business-hours.zone=UTC", "store.support.business-hours.weekly.wednesday=09:00-18:00"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class ConversationOutsideHoursHandoffPostgresTest {

    private static final String CUSTOMER_PATH = "/api/v1/support/conversations";
    private static final long CUSTOMER = 471_901_001L;
    private static final Instant WEDNESDAY_NIGHT = Instant.parse("2026-12-16T20:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private ConversationRepository conversations;
    @Autowired private ConversationEventRepository conversationEvents;
    @Autowired private OutboxRepository outbox;
    @MockitoBean private Clock clock;

    @Test
    void outsideHoursHandoffStillWaitsForAnAgentAndNotifiesOnce() throws Exception {
        when(clock.instant()).thenReturn(WEDNESDAY_NIGHT);
        String customer = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(CUSTOMER, MemberRole.CUSTOMER).tokenValue();
        String opened = mvc.perform(post(CUSTOMER_PATH).header(HttpHeaders.AUTHORIZATION, customer)
                .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(JsonPath.read(opened, "$.dataBody.id"));

        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff", id).header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("WAITING_AGENT"))
                .andExpect(jsonPath("$.dataBody.handoffNotice.code.code").value("RECEIVED_OUTSIDE_HOURS"))
                .andExpect(jsonPath("$.dataBody.handoffNotice.nextOpenAt").value("2026-12-23T09:00:00Z"));
        }

        var stored = conversations.findById(id).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(WAITING_AGENT);
        assertThat(stored.getHandoffRequestedAt()).isEqualTo(WEDNESDAY_NIGHT);
        assertThat(conversationEvents.findByConversationIdOrderByIdAsc(id)).singleElement()
            .satisfies(event -> assertThat(event.getKind()).isEqualTo(HANDOFF_REQUESTED));
        assertThat(outbox.findAll().stream().filter(row -> row.getAggregateId().equals(Long.toString(id))).toList()).singleElement()
            .satisfies(row -> assertThat(row.getEventType()).isEqualTo(ConversationHandoffRequestedMessage.EVENT_TYPE));
    }
}
