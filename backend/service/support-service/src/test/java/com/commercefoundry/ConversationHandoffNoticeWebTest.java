package com.commercefoundry;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.domain.model.HandoffNoticeCode;
import com.commercefoundry.domainlayer.guestsession.application.port.in.GuestSessionInternalUseCase;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.jayway.jsonpath.JsonPath;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 상담 영업시간이 켜진 쇼핑몰의 고객 대화 상세 (#471) — 상담원 대기일 때만 안내가 붙고, 이관 자체는 영업시간과 무관하다.
 * 일정은 합성 값(UTC 수요일 09:00-18:00)이다 — 실제 쇼핑몰 영업시간이 아니다.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:handoff-notice-web;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS support",
    "store.support.guest-handoff=true",
    "store.support.business-hours.enabled=true",
    "store.support.business-hours.zone=UTC",
    "store.support.business-hours.weekly.wednesday=09:00-18:00",
    "store.support.business-hours.expected-response-minutes=30"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ConversationHandoffNoticeWebTest {

    private static final String OPEN = "/api/v1/support/conversations";
    private static final Instant WEDNESDAY_NIGHT = Instant.parse("2026-12-16T20:00:00Z");
    private static final Instant WEDNESDAY_NOON = Instant.parse("2026-12-16T12:00:00Z");

    @Autowired private MockMvc mvc;
    @Autowired private GuestSessionInternalUseCase guests;
    @MockitoBean private Clock clock;

    @Test
    void waitingConversationCarriesTheNoticeAndOtherStatesKeepTheExistingShape() throws Exception {
        when(clock.instant()).thenReturn(WEDNESDAY_NIGHT);
        String auth = bearer(TestTokens.MEMBER_ID + 40, MemberRole.CUSTOMER);
        String opened = mvc.perform(post(OPEN).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("AI_ACTIVE"))
            .andExpect(jsonPath("$.dataBody.handoffNotice").doesNotHaveJsonPath())
            .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(opened, "$.dataBody.id");

        // 영업시간 밖이어도 이관은 그대로 상담원 대기다
        mvc.perform(post(OPEN + "/" + id + "/handoff").header("Authorization", auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("WAITING_AGENT"))
            .andExpect(jsonPath("$.dataBody.handoffNotice.code.code").value("RECEIVED_OUTSIDE_HOURS"))
            .andExpect(jsonPath("$.dataBody.handoffNotice.code.name").value(HandoffNoticeCode.RECEIVED_OUTSIDE_HOURS.getDisplayName()))
            .andExpect(jsonPath("$.dataBody.handoffNotice.nextOpenAt").value("2026-12-23T09:00:00Z"))
            .andExpect(jsonPath("$.dataBody.handoffNotice.expectedResponseMinutes").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.dataBody.handoffNotice.closesAt").doesNotHaveJsonPath());

        // 안내는 조회 시점 계산값이다 — 같은 대화도 영업시간 안에 다시 읽으면 바뀐다
        when(clock.instant()).thenReturn(WEDNESDAY_NOON);
        mvc.perform(get(OPEN + "/" + id).header("Authorization", auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.handoffNotice.code.code").value("RECEIVED_WITHIN_HOURS"))
            .andExpect(jsonPath("$.dataBody.handoffNotice.closesAt").value("2026-12-16T18:00:00Z"))
            .andExpect(jsonPath("$.dataBody.handoffNotice.expectedResponseMinutes").value(30))
            .andExpect(jsonPath("$.dataBody.handoffNotice.nextOpenAt").doesNotHaveJsonPath());
        mvc.perform(post(OPEN).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.id").value(id))
            .andExpect(jsonPath("$.dataBody.handoffNotice.code.code").value("RECEIVED_WITHIN_HOURS"));

        mvc.perform(post(OPEN + "/" + id + "/handoff/cancel").header("Authorization", auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("AI_ACTIVE"))
            .andExpect(jsonPath("$.dataBody.handoffNotice").doesNotHaveJsonPath());
    }

    @Test
    void guestNoticeFollowsTheConversationLanguage() throws Exception {
        when(clock.instant()).thenReturn(WEDNESDAY_NIGHT);
        var guest = guests.issue();
        String opened = mvc.perform(post(OPEN).header("X-Support-Guest-Token", guest.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"EN\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(opened, "$.dataBody.id");

        mvc.perform(post(OPEN + "/" + id + "/handoff").header("X-Support-Guest-Token", guest.token()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("WAITING_AGENT"))
            .andExpect(jsonPath("$.dataBody.handoffNotice.code.name").value(HandoffNoticeCode.RECEIVED_OUTSIDE_HOURS.getDisplayNameEn()))
            .andExpect(jsonPath("$.dataBody.handoffNotice.code.description").value(HandoffNoticeCode.RECEIVED_OUTSIDE_HOURS.getDescriptionEn()));
    }

    private static String bearer(long id, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(id, role).tokenValue();
    }
}
