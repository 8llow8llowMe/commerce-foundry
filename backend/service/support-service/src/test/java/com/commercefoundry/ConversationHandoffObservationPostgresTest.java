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
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 장기 미수락 관측 (#471) — 실제 PostgreSQL 에서 상태 · 요청 시각 경계 · 정렬 · keyset 커서와 영업 시작 기준 대기 시작점을 본다.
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
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private Clock clock;

    /** 시험끼리 대기 행을 나누지 않는다 — 관측은 날짜와 무관하게 경계 이하의 대기를 모두 읽는다. */
    @BeforeEach
    void clearConversations() {
        for (String table : List.of("support.support_conversation_event", "support.support_message", "support.support_conversation", "support.outbox")) {
            jdbc.update("delete from " + table);
        }
    }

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

    /**
     * keyset 커서 — 같은 요청 시각은 아이디로 가르고, 직전 응답 마지막 item 의 값을 그대로 넘기면 다음 페이지가 빠짐 · 겹침 없이 이어진다.
     * 상담원 대기가 아닌 대화(상담 중 · 해결 · 종료)는 요청 시각이 더 이르더라도 빠진다.
     */
    @Test
    void cursorContinuesAfterTheLastItemWithTheIdBreakingTies() throws Exception {
        long humanActive = handoff(471_903_001L, "2026-12-16T06:00:00Z");
        long resolved = handoff(471_903_002L, "2026-12-16T06:10:00Z");
        long closed = handoff(471_903_003L, "2026-12-16T06:20:00Z");
        jdbc.update("update support.support_conversation set status = 'HUMAN_ACTIVE', assignee_member_id = 1 where id = ?", humanActive);
        jdbc.update("update support.support_conversation set status = 'RESOLVED', open_member_id = null where id = ?", resolved);
        jdbc.update("update support.support_conversation set status = 'CLOSED', open_member_id = null where id = ?", closed);
        long first = handoff(471_903_004L, "2026-12-16T07:00:00Z");
        long second = handoff(471_903_005L, "2026-12-16T07:00:00Z");
        long later = handoff(471_903_006L, "2026-12-16T07:30:00Z");
        List<String> tied = Stream.of(first, second).sorted().map(String::valueOf).toList();

        when(clock.instant()).thenReturn(Instant.parse("2026-12-16T09:45:00Z"));
        String page1 = observe(null, null)
            .andExpect(jsonPath("$.dataBody.items.length()").value(1))
            .andExpect(jsonPath("$.dataBody.items[0].conversationId").value(tied.get(0)))
            .andExpect(jsonPath("$.dataBody.items[0].handoffRequestedAt").value("2026-12-16T07:00:00Z"))
            .andExpect(jsonPath("$.dataBody.hasMore").value(true))
            .andReturn().getResponse().getContentAsString();

        String page2 = observe(JsonPath.read(page1, "$.dataBody.items[0].handoffRequestedAt"), JsonPath.read(page1, "$.dataBody.items[0].conversationId"))
            .andExpect(jsonPath("$.dataBody.items.length()").value(1))
            .andExpect(jsonPath("$.dataBody.items[0].conversationId").value(tied.get(1)))
            .andExpect(jsonPath("$.dataBody.items[0].waitingSince").value("2026-12-16T09:00:00Z"))
            .andExpect(jsonPath("$.dataBody.hasMore").value(true))
            .andReturn().getResponse().getContentAsString();

        observe(JsonPath.read(page2, "$.dataBody.items[0].handoffRequestedAt"), JsonPath.read(page2, "$.dataBody.items[0].conversationId"))
            .andExpect(jsonPath("$.dataBody.items.length()").value(1))
            .andExpect(jsonPath("$.dataBody.items[0].conversationId").value(Long.toString(later)))
            .andExpect(jsonPath("$.dataBody.hasMore").value(false));

        // 커서가 마지막 행이면 빈 페이지다
        observe("2026-12-16T07:30:00Z", Long.toString(later))
            .andExpect(jsonPath("$.dataBody.items.length()").value(0))
            .andExpect(jsonPath("$.dataBody.hasMore").value(false));

        // 영업시간 밖이면 커서와 무관하게 비운다
        when(clock.instant()).thenReturn(Instant.parse("2026-12-16T20:00:00Z"));
        observe("2026-12-16T07:00:00Z", tied.get(0))
            .andExpect(jsonPath("$.dataBody.businessHours.code").value("CLOSED"))
            .andExpect(jsonPath("$.dataBody.items.length()").value(0));
    }

    private ResultActions observe(String afterHandoffRequestedAt, String afterConversationId) throws Exception {
        var request = get(OBSERVATION_PATH).param("minWaitMinutes", "30").param("size", "1").header(HttpHeaders.AUTHORIZATION, operations());
        if (afterHandoffRequestedAt != null) {
            request.param("afterHandoffRequestedAt", afterHandoffRequestedAt).param("afterConversationId", afterConversationId);
        }
        return mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.businessHours.code").exists());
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
