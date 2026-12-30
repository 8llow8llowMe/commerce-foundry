package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.SupportAdminAuditProcessor;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationRetentionHoldAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRetentionHoldRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.MessageRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationRetentionHoldAdminFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRetentionHoldProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold.Release;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** 대화별 보존 보류 어드민 API(#470) 슬라이스 — 실제 Facade · Processor · Presenter · 예외 처리에 저장소 포트만 가짜로 둔다. 테스트 값은 모두 합성이다. */
@WebMvcTest(ConversationRetentionHoldAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class, ConversationRetentionHoldAdminFacade.class,
    ConversationRetentionHoldProcessor.class, ConversationRetentionHoldAdminPresenter.class, SupportAdminAuditProcessor.class})
class ConversationRetentionHoldAdminControllerTest {

    private static final String PATH = "/api/v1/admin/support/conversations/101/retention-holds";
    private static final long HOLD_ID = 9_007_199_254_740_993L;
    private static final String RELEASE = PATH + "/" + HOLD_ID + "/release";
    private static final String PLACE_BODY = "{\"reason\":\"CUSTOMER_DISPUTE\"}";
    private static final String RELEASE_BODY = "{\"reason\":\"REASON_ENDED\"}";
    private static final Instant PLACED_AT = Instant.parse("2026-12-30T03:00:00.000001Z");
    private static final Instant NOW = Instant.parse("2026-12-31T03:00:00.000002Z");

    @Autowired MockMvcTester mvc;
    @MockitoBean ConversationRepositoryPort conversations;
    @MockitoBean ConversationRetentionHoldRepositoryPort holds;
    @MockitoBean MessageRepositoryPort messages;
    @MockitoBean SnowflakeIdGenerator ids;
    @MockitoBean Clock clock;
    private final List<ConversationRetentionHold> stored = new ArrayList<>();

    @BeforeEach
    void stubs() {
        var conversation = Optional.of(Conversation.create(101, 5L, null, ConversationLocale.KO));
        given(conversations.findById(101)).willReturn(conversation);
        given(conversations.findByIdForUpdateWaiting(101)).willReturn(conversation);
        given(holds.findByConversationId(101)).willAnswer(call -> List.copyOf(stored));
        given(holds.saveAndFlush(any())).willAnswer(call -> {
            ConversationRetentionHold hold = call.getArgument(0);
            stored.removeIf(row -> row.id() == hold.id());
            stored.addFirst(hold);
            return hold;
        });
        given(ids.generateId()).willReturn(HOLD_ID);
        given(clock.instant()).willReturn(NOW);
    }

    @ParameterizedTest
    @CsvSource({"GET, " + PATH, "POST, " + PATH, "POST, " + RELEASE})
    void everyHandlerRejectsAnonymousAndCustomer(String method, String uri) {
        assertThat(exchange(HttpMethod.valueOf(method), uri, PLACE_BODY, null)).hasStatus(401);
        assertThat(exchange(HttpMethod.valueOf(method), uri, PLACE_BODY, MemberRole.CUSTOMER)).hasStatus(403);
        verifyNoInteractions(conversations, holds, messages);
    }

    @Test
    @DisplayName("STAFF 는 볼 수만 있고 걸거나 풀 수 없다")
    void staffMayOnlyRead() {
        SecurityEnvelopeAssertions.assertEnvelope(exchange(HttpMethod.POST, PATH, PLACE_BODY, MemberRole.STAFF).getResponse(), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(exchange(HttpMethod.POST, RELEASE, RELEASE_BODY, MemberRole.STAFF).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(conversations, holds, messages);
        assertThat(exchange(HttpMethod.GET, PATH, null, MemberRole.STAFF)).hasStatusOk();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    void readShowsTheActiveHoldAndTheHistoryWithStringIds(MemberRole role) {
        stored.add(active(ConversationRetentionHoldReason.LEGAL_REQUEST));
        stored.add(new ConversationRetentionHold(7, 101, ConversationRetentionHoldReason.CUSTOMER_DISPUTE, 98, PLACED_AT.minusSeconds(60),
            new Release(ConversationRetentionHoldReleaseReason.PLACED_BY_MISTAKE, 97, PLACED_AT.minusSeconds(30)), 1L));
        given(messages.existsErasedContent(101)).willReturn(true);

        var result = exchange(HttpMethod.GET, PATH, null, role);

        assertThat(result).hasStatusOk();
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody").asMap().containsOnlyKeys("conversationId", "contentErased", "activeHold", "holds")
            .containsEntry("conversationId", "101").containsEntry("contentErased", true);
        body.extractingPath("$.dataBody.activeHold").asMap().containsOnlyKeys("holdId", "reason", "placedByMemberId", "placedAt", "release")
            .containsEntry("holdId", "9007199254740993").containsEntry("placedByMemberId", "98").containsEntry("placedAt", PLACED_AT.toString())
            .containsEntry("release", null);
        body.extractingPath("$.dataBody.activeHold.reason").asMap().containsOnlyKeys("code", "name", "description")
            .containsEntry("code", "LEGAL_REQUEST").containsEntry("name", "법적 · 기관 요청");
        body.extractingPath("$.dataBody.holds[*].holdId").asArray().containsExactly("9007199254740993", "7");
        body.extractingPath("$.dataBody.holds[1].release").asMap().containsOnlyKeys("reason", "releasedByMemberId", "releasedAt")
            .containsEntry("releasedByMemberId", "97").containsEntry("releasedAt", PLACED_AT.minusSeconds(30).toString());
        body.extractingPath("$.dataBody.holds[1].release.reason.code").isEqualTo("PLACED_BY_MISTAKE");
        verify(conversations, never()).findByIdForUpdateWaiting(anyLong());
    }

    @Test
    void aConversationWithoutHoldsHasANullActiveHoldAndAnEmptyHistory() {
        var body = assertThat(exchange(HttpMethod.GET, PATH, null, MemberRole.STAFF)).hasStatusOk().bodyJson();

        body.extractingPath("$.dataBody").asMap().containsEntry("contentErased", false).containsEntry("activeHold", null);
        body.extractingPath("$.dataBody.holds").asArray().isEmpty();
    }

    @Test
    @DisplayName("새로 걸면 201, 같은 사유로 다시 걸면 200, 다른 사유면 409 SUPPORT_032 다")
    void place() {
        var created = exchange(HttpMethod.POST, PATH, PLACE_BODY, MemberRole.MANAGER);

        assertThat(created).hasStatus(201);
        assertThat(created).bodyJson().extractingPath("$.dataBody").asMap().containsOnlyKeys("conversationId", "contentErased", "activeHold", "holds");
        assertThat(created).bodyJson().extractingPath("$.dataBody.activeHold").asMap().containsEntry("holdId", "9007199254740993")
            .containsEntry("placedByMemberId", Long.toString(TestTokens.MEMBER_ID)).containsEntry("placedAt", NOW.toString());

        var again = exchange(HttpMethod.POST, PATH, PLACE_BODY, MemberRole.MANAGER);
        assertThat(again).hasStatus(200);
        assertThat(again).bodyJson().extractingPath("$.dataBody.holds[*].holdId").asArray().containsExactly("9007199254740993");

        assertError(exchange(HttpMethod.POST, PATH, "{\"reason\":\"LEGAL_REQUEST\"}", MemberRole.MANAGER), 409, "SUPPORT_032");
        verify(holds).saveAndFlush(any());
    }

    @Test
    @DisplayName("풀면 200, 같은 사유로 다시 풀면 200, 다른 사유면 409 SUPPORT_032, 그 대화의 보류가 아니면 404 SUPPORT_033 이다")
    void release() {
        stored.add(active(ConversationRetentionHoldReason.CUSTOMER_DISPUTE));

        var released = exchange(HttpMethod.POST, RELEASE, RELEASE_BODY, MemberRole.MANAGER);

        assertThat(released).hasStatus(200);
        assertThat(released).bodyJson().extractingPath("$.dataBody").asMap().containsOnlyKeys("conversationId", "contentErased", "activeHold", "holds")
            .containsEntry("activeHold", null);
        assertThat(released).bodyJson().extractingPath("$.dataBody.holds[0].release").asMap()
            .containsEntry("releasedByMemberId", Long.toString(TestTokens.MEMBER_ID)).containsEntry("releasedAt", NOW.toString());

        assertThat(exchange(HttpMethod.POST, RELEASE, RELEASE_BODY, MemberRole.MANAGER)).hasStatus(200);
        assertError(exchange(HttpMethod.POST, RELEASE, "{\"reason\":\"PLACED_BY_MISTAKE\"}", MemberRole.MANAGER), 409, "SUPPORT_032");
        assertError(exchange(HttpMethod.POST, PATH + "/8/release", RELEASE_BODY, MemberRole.MANAGER), 404, "SUPPORT_033");
        verify(holds).saveAndFlush(any());
    }

    @Test
    void missingConversationIsNotFoundAndALockTimeoutIsAConflict() {
        given(conversations.findById(101)).willReturn(Optional.empty());
        given(conversations.findByIdForUpdateWaiting(101)).willReturn(Optional.empty());
        assertError(exchange(HttpMethod.GET, PATH, null, MemberRole.STAFF), 404, "SUPPORT_010");
        assertError(exchange(HttpMethod.POST, PATH, PLACE_BODY, MemberRole.MANAGER), 404, "SUPPORT_010");
        assertError(exchange(HttpMethod.POST, RELEASE, RELEASE_BODY, MemberRole.MANAGER), 404, "SUPPORT_010");

        given(conversations.findByIdForUpdateWaiting(101)).willThrow(new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE));
        assertError(exchange(HttpMethod.POST, PATH, PLACE_BODY, MemberRole.MANAGER), 409, "SUPPORT_012");
        assertError(exchange(HttpMethod.POST, RELEASE, RELEASE_BODY, MemberRole.MANAGER), 409, "SUPPORT_012");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"reason\":null}", "{\"reason\":\"\"}", "{\"reason\":\"OTHER\"}", "{\"reason\":\"customer_dispute\"}",
        "{\"reason\":\"고객이 항의함\"}"})
    @DisplayName("사유는 목록의 코드만 받는다 — 걸기는 SUPPORT_135, 풀기는 SUPPORT_136 이다")
    void reasonsOutsideTheListUseTheFieldCode(String body) {
        assertError(exchange(HttpMethod.POST, PATH, body, MemberRole.MANAGER), 400, "SUPPORT_135");
        assertError(exchange(HttpMethod.POST, RELEASE, body, MemberRole.MANAGER), 400, "SUPPORT_136");
        verifyNoInteractions(conversations, holds, messages);
    }

    @Test
    void theReasonsOfTheTwoRequestsAreNotInterchangeable() {
        assertError(exchange(HttpMethod.POST, PATH, RELEASE_BODY, MemberRole.MANAGER), 400, "SUPPORT_135");
        assertError(exchange(HttpMethod.POST, RELEASE, PLACE_BODY, MemberRole.MANAGER), 400, "SUPPORT_136");
    }

    /** DTO 의 정규식은 enum 을 손으로 옮긴 목록이라, 사유가 늘면 여기서 어긋난다. */
    @Test
    void everyReasonInTheEnumsIsAccepted() {
        for (var reason : ConversationRetentionHoldReason.values()) {
            stored.clear();
            assertThat(exchange(HttpMethod.POST, PATH, "{\"reason\":\"" + reason + "\"}", MemberRole.MANAGER)).as("%s", reason).hasStatus(201);
        }
        for (var reason : ConversationRetentionHoldReleaseReason.values()) {
            stored.clear();
            stored.add(active(ConversationRetentionHoldReason.CUSTOMER_DISPUTE));
            assertThat(exchange(HttpMethod.POST, RELEASE, "{\"reason\":\"" + reason + "\"}", MemberRole.MANAGER)).as("%s", reason).hasStatus(200);
        }
    }

    @Test
    void invalidPathsAndBodies() {
        assertError(exchange(HttpMethod.GET, PATH.replace("101", "0"), null, MemberRole.STAFF), 400, "SUPPORT_116");
        assertError(exchange(HttpMethod.POST, PATH.replace("101", "0"), PLACE_BODY, MemberRole.MANAGER), 400, "SUPPORT_116");
        assertError(exchange(HttpMethod.POST, PATH + "/0/release", RELEASE_BODY, MemberRole.MANAGER), 400, "SUPPORT_137");
        assertError(exchange(HttpMethod.POST, PATH + "/-1/release", RELEASE_BODY, MemberRole.MANAGER), 400, "SUPPORT_137");
        assertError(exchange(HttpMethod.POST, PATH + "/x/release", RELEASE_BODY, MemberRole.MANAGER), 400, "SUPPORT_100");
        assertError(exchange(HttpMethod.GET, PATH.replace("101", "x"), null, MemberRole.STAFF), 400, "SUPPORT_100");
        assertError(exchange(HttpMethod.POST, PATH, "{\"reason\":", MemberRole.MANAGER), 400, "SUPPORT_100");
        assertError(exchange(HttpMethod.POST, PATH, "{\"reason\":{}}", MemberRole.MANAGER), 400, "SUPPORT_100");
        assertError(exchange(HttpMethod.POST, PATH, null, MemberRole.MANAGER), 400, "SUPPORT_100");
        assertError(exchange(HttpMethod.POST, RELEASE, null, MemberRole.MANAGER), 400, "SUPPORT_100");
        verifyNoInteractions(conversations, holds, messages);
    }

    @Test
    @DisplayName("사유 밖의 필드는 저장하지도 돌려주지도 않는다")
    void otherFieldsAreIgnored() {
        var result = exchange(HttpMethod.POST, PATH, "{\"reason\":\"LEGAL_REQUEST\",\"memo\":\"합성 메모\"}", MemberRole.MANAGER);
        assertThat(result).hasStatus(201);
        assertThat(result).bodyText().doesNotContain("합성 메모", "memo");
    }

    private static ConversationRetentionHold active(ConversationRetentionHoldReason reason) {
        return new ConversationRetentionHold(HOLD_ID, 101, reason, 98, PLACED_AT, null, 0L);
    }

    private MvcTestResult exchange(HttpMethod method, String uri, String body, MemberRole role) {
        var request = mvc.method(method).uri(uri);
        if (role != null) {
            request = request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue());
        }
        if (body != null && method == HttpMethod.POST) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    private static void assertError(MvcTestResult result, int status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }
}
