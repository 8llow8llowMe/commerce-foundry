package com.commercefoundry;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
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
 * 장기 미수락 관측 (#471) — 실제 PostgreSQL 에서 상태 · 요청 시각 경계 · 정렬과 영업 시작 기준 대기 시작점을 본다.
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
class ConversationHandoffObservationPostgresTest {

    private static final String CUSTOMER_PATH = "/api/v1/support/conversations";
    private static final String OBSERVATION_PATH = "/internal/v1/support/handoff-observations";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @MockitoBean private Clock clock;

    @Test
    void observesOnlyLongWaitingConversationsCountedFromTheOpening() throws Exception {
        long beforeOpening = handoff(471_902_001L, "2026-12-16T07:00:00Z");
        long earlyMorning = handoff(471_902_002L, "2026-12-16T08:30:00Z");
        long cancelled = handoff(471_902_003L, "2026-12-16T08:40:00Z");
        cancel(471_902_003L, cancelled, "2026-12-16T08:50:00Z");
        long recent = handoff(471_902_004L, "2026-12-16T09:20:00Z");

        // 09:45 — 개장 09:00 뒤 30분이 지났다. 요청 09:15 이하만 대상이고 대기 시작점은 개장 시각이다. 취소한 대화 · 09:20 요청은 빠진다
        when(clock.instant()).thenReturn(Instant.parse("2026-12-16T09:45:00Z"));
        mvc.perform(get(OBSERVATION_PATH).param("minWaitMinutes", "30").param("size", "1").header(HttpHeaders.AUTHORIZATION, operations()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.businessHours.code").value("OPEN"))
            .andExpect(jsonPath("$.dataBody.items.length()").value(1))
            .andExpect(jsonPath("$.dataBody.items[0].conversationId").value(Long.toString(beforeOpening)))
            .andExpect(jsonPath("$.dataBody.items[0].handoffRequestedAt").value("2026-12-16T07:00:00Z"))
            .andExpect(jsonPath("$.dataBody.items[0].waitingSince").value("2026-12-16T09:00:00Z"))
            .andExpect(jsonPath("$.dataBody.hasMore").value(true));
        mvc.perform(get(OBSERVATION_PATH).param("minWaitMinutes", "30").header(HttpHeaders.AUTHORIZATION, operations()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.items.length()").value(2))
            .andExpect(jsonPath("$.dataBody.items[1].conversationId").value(Long.toString(earlyMorning)))
            .andExpect(jsonPath("$.dataBody.hasMore").value(false));

        // 09:50 — 09:20 요청도 30분이 찼다(경계 포함)
        when(clock.instant()).thenReturn(Instant.parse("2026-12-16T09:50:00Z"));
        mvc.perform(get(OBSERVATION_PATH).param("minWaitMinutes", "30").header(HttpHeaders.AUTHORIZATION, operations()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.items.length()").value(3))
            .andExpect(jsonPath("$.dataBody.items[2].conversationId").value(Long.toString(recent)))
            .andExpect(jsonPath("$.dataBody.items[2].waitingSince").value("2026-12-16T09:20:00Z"));

        // 20:00 — 영업시간 밖이라 비운다
        when(clock.instant()).thenReturn(Instant.parse("2026-12-16T20:00:00Z"));
        mvc.perform(get(OBSERVATION_PATH).param("minWaitMinutes", "30").header(HttpHeaders.AUTHORIZATION, operations()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.businessHours.code").value("CLOSED"))
            .andExpect(jsonPath("$.dataBody.items.length()").value(0));
    }

    private long handoff(long memberId, String at) throws Exception {
        when(clock.instant()).thenReturn(Instant.parse(at));
        String opened = mvc.perform(post(CUSTOMER_PATH).header(HttpHeaders.AUTHORIZATION, customer(memberId))
                .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(JsonPath.read(opened, "$.dataBody.id"));
        mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff", id).header(HttpHeaders.AUTHORIZATION, customer(memberId)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("WAITING_AGENT"));
        return id;
    }

    private void cancel(long memberId, long id, String at) throws Exception {
        when(clock.instant()).thenReturn(Instant.parse(at));
        mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff/cancel", id).header(HttpHeaders.AUTHORIZATION, customer(memberId)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("AI_ACTIVE"));
    }

    private static String customer(long memberId) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, MemberRole.CUSTOMER).tokenValue();
    }

    private static String operations() {
        return TestServiceTokens.bearer("operations-service", "support-service");
    }
}
