package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.conversation.application.command.ConversationStatusChangeCommand;
import com.commercefoundry.domainlayer.conversation.application.model.ConversationAdminQuery;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAdminUseCase;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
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

@WebMvcTest(ConversationAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class ConversationAdminControllerTest {

    private static final String PATH = "/api/v1/admin/support/conversations";
    private static final String RESOLVE = "{\"status\":\"RESOLVED\"}";
    private static final String WAIT_AS_OF = "2026-12-03T04:00:00Z";

    @Autowired MockMvcTester mvc;
    @MockitoBean ConversationAdminUseCase useCase;

    @ParameterizedTest
    @CsvSource({"GET, ''", "GET, /101", "POST, /101/assign", "PATCH, /101/status", "GET, /101/messages", "POST, /101/messages"})
    void everyHandlerRejectsAnonymousAndCustomer(String method, String suffix) {
        String body = suffix.endsWith("/assign") ? "{\"assigneeMemberId\":\"5\"}" : RESOLVE;
        assertThat(exchange(HttpMethod.valueOf(method), suffix, body, null)).hasStatus(401);
        assertThat(exchange(HttpMethod.valueOf(method), suffix, body, MemberRole.CUSTOMER)).hasStatus(403);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    @DisplayName("큐 · 상세는 CS_READ 라 MANAGER · STAFF 모두 볼 수 있다")
    void csReadersMayReadTheQueue(MemberRole role) {
        assertThat(exchange(HttpMethod.GET, "", null, role)).hasStatusOk();
        assertThat(exchange(HttpMethod.GET, "/101", null, role)).hasStatusOk();
        verify(useCase).list(new ConversationAdminQuery(null, false, 0, 20, null, null, null), TestTokens.MEMBER_ID);
        verify(useCase).get(101);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    void csReadersMayFilterTheQueueWithAFixedAsOf(MemberRole role) {
        String query = "?waitMinMinutes=5&waitMaxMinutes=15&waitAsOf=" + WAIT_AS_OF + "&assignee=ME&page=1&size=10";
        assertThat(exchange(HttpMethod.GET, query, null, role)).hasStatusOk();
        Instant asOf = Instant.parse(WAIT_AS_OF);
        var window = new HandoffRequestedWindow(asOf.minusSeconds(900), asOf.minusSeconds(300));
        verify(useCase).list(new ConversationAdminQuery(null, true, 1, 10, window, null, null), TestTokens.MEMBER_ID);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    void csReadersMayFilterByInquiryAloneOrWithTheOtherConditions(MemberRole role) {
        assertThat(exchange(HttpMethod.GET, "?category=DELIVERY", null, role)).hasStatusOk();
        verify(useCase).list(new ConversationAdminQuery(null, false, 0, 20, null, InquiryCategory.DELIVERY, null), TestTokens.MEMBER_ID);

        String query = "?status=WAITING_AGENT&assignee=ME&waitMinMinutes=5&waitAsOf=" + WAIT_AS_OF + "&category=OTHER&urgency=URGENT&page=1&size=10";
        assertThat(exchange(HttpMethod.GET, query, null, role)).hasStatusOk();
        verify(useCase).list(new ConversationAdminQuery(ConversationStatus.WAITING_AGENT, true, 1, 10,
            new HandoffRequestedWindow(null, Instant.parse(WAIT_AS_OF).minusSeconds(300)), InquiryCategory.OTHER, InquiryUrgency.URGENT),
            TestTokens.MEMBER_ID);
    }

    @Test
    void inquiryFilterDoesNotChangeTheQueuePermissions() {
        assertThat(exchange(HttpMethod.GET, "?category=ORDER&urgency=NORMAL", null, null)).hasStatus(401);
        assertThat(exchange(HttpMethod.GET, "?category=ORDER&urgency=NORMAL", null, MemberRole.CUSTOMER)).hasStatus(403);
        verifyNoInteractions(useCase);
    }

    @Test
    void waitingRangeUsesZeroAsTheDefaultMinimumAndAllowsAnOmittedMaximum() {
        Instant asOf = Instant.parse(WAIT_AS_OF);
        assertThat(exchange(HttpMethod.GET, "?waitMaxMinutes=5&waitAsOf=" + WAIT_AS_OF, null, MemberRole.STAFF)).hasStatusOk();
        verify(useCase).list(new ConversationAdminQuery(null, false, 0, 20, new HandoffRequestedWindow(asOf.minusSeconds(300), asOf), null, null),
            TestTokens.MEMBER_ID);

        String query = "?status=WAITING_AGENT&waitMinMinutes=15&waitAsOf=" + WAIT_AS_OF;
        assertThat(exchange(HttpMethod.GET, query, null, MemberRole.STAFF)).hasStatusOk();
        verify(useCase).list(new ConversationAdminQuery(ConversationStatus.WAITING_AGENT, false, 0, 20,
            new HandoffRequestedWindow(null, asOf.minusSeconds(900)), null, null), TestTokens.MEMBER_ID);
    }

    @Test
    void waitingRangeDoesNotChangeTheQueuePermissions() {
        String query = "?waitMaxMinutes=5&waitAsOf=" + WAIT_AS_OF;
        assertThat(exchange(HttpMethod.GET, query, null, null)).hasStatus(401);
        assertThat(exchange(HttpMethod.GET, query, null, MemberRole.CUSTOMER)).hasStatus(403);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "?waitMinMinutes=5",
        "?waitAsOf=" + WAIT_AS_OF,
        "?waitMinMinutes=-1&waitAsOf=" + WAIT_AS_OF,
        "?waitMaxMinutes=-1&waitAsOf=" + WAIT_AS_OF,
        "?waitMaxMinutes=0&waitAsOf=" + WAIT_AS_OF,
        "?waitMinMinutes=5&waitMaxMinutes=5&waitAsOf=" + WAIT_AS_OF,
        "?waitMinMinutes=15&waitMaxMinutes=5&waitAsOf=" + WAIT_AS_OF,
        "?status=HUMAN_ACTIVE&waitMinMinutes=5&waitAsOf=" + WAIT_AS_OF,
        "?waitMinMinutes=5&waitAsOf=0000-01-01T00:00:00Z",
        "?waitMinMinutes=5&waitAsOf=2026-12-03T04:00:00-01:00",
        "?waitMinMinutes=5&waitAsOf=2026-12-03T04:00:00.000000001Z"
    })
    void invalidWaitingRangesUseTheWaitRangeCode(String query) {
        assertCode(exchange(HttpMethod.GET, query, null, MemberRole.MANAGER), "SUPPORT_122");
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "?waitMinMinutes=invalid&waitAsOf=" + WAIT_AS_OF,
        "?waitMinMinutes=5&waitAsOf=invalid",
        "?waitMinMinutes=5&waitAsOf=2026-12-03T04:00:00",
        "?waitMaxMinutes=2147483648&waitAsOf=" + WAIT_AS_OF
    })
    void waitingRangeBindingErrorsUseTheGeneralInputCode(String query) {
        assertCode(exchange(HttpMethod.GET, query, null, MemberRole.MANAGER), "SUPPORT_100");
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    @DisplayName("메시지 읽기는 CS_READ 라 STAFF 도 볼 수 있다 (#471 A3 결정 3)")
    void csReadersMayReadMessages(MemberRole role) {
        assertThat(exchange(HttpMethod.GET, "/101/messages?cursor=2&size=10", null, role)).hasStatusOk();
        verify(useCase).messages(101, 2, 10);
    }

    @Test
    @DisplayName("상담원 답장은 CS_MANAGE · 토큰의 memberId 로 유스케이스에 닿고, STAFF 는 403 이다")
    void agentReplyUsesTokenMemberAndStaffIsForbidden() {
        String key = "12345678-1234-1234-1234-123456789abc";
        assertThat(mvc.post().uri(PATH + "/101/messages").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER)).header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"확인해 드릴게요\"}").exchange()).hasStatusOk();
        verify(useCase).sendMessage(101, key, "확인해 드릴게요", TestTokens.MEMBER_ID);
        SecurityEnvelopeAssertions.assertEnvelope(exchange(HttpMethod.POST, "/101/messages", "{\"content\":\"x\"}", MemberRole.STAFF).getResponse(),
            SecurityErrorCode.FORBIDDEN);
        assertCode(exchange(HttpMethod.POST, "/101/messages", "{\"content\":", MemberRole.MANAGER), "SUPPORT_100");
    }

    @Test
    @DisplayName("수락 · 해결 · 종료는 CS_MANAGE 라 STAFF 는 403 이다 (사용자 결정 4)")
    void staffCannotAcceptOrClose() {
        SecurityEnvelopeAssertions.assertEnvelope(exchange(HttpMethod.POST, "/101/assign", null, MemberRole.STAFF).getResponse(),
            SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(exchange(HttpMethod.PATCH, "/101/status", RESOLVE, MemberRole.STAFF).getResponse(),
            SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(useCase);
    }

    @Test
    @DisplayName("매니저의 본문 없는 수락과 상태 변경은 토큰의 memberId로 처리한다")
    void managerActsAsThemselves() {
        assertThat(exchange(HttpMethod.POST, "/101/assign", null, MemberRole.MANAGER)).hasStatusOk();
        assertThat(exchange(HttpMethod.PATCH, "/101/status", RESOLVE, MemberRole.MANAGER)).hasStatusOk();
        assertThat(exchange(HttpMethod.PATCH, "/101/status", "{\"status\":\"CLOSED\"}", MemberRole.MANAGER)).hasStatusOk();
        assertThat(exchange(HttpMethod.GET, "?status=HUMAN_ACTIVE&assignee=ME&page=2&size=50", null, MemberRole.MANAGER)).hasStatusOk();
        verify(useCase).assign(101, TestTokens.MEMBER_ID);
        verify(useCase).changeStatus(101, new ConversationStatusChangeCommand(ConversationStatus.RESOLVED), TestTokens.MEMBER_ID);
        verify(useCase).changeStatus(101, new ConversationStatusChangeCommand(ConversationStatus.CLOSED), TestTokens.MEMBER_ID);
        verify(useCase).list(new ConversationAdminQuery(ConversationStatus.HUMAN_ACTIVE, true, 2, 50, null, null, null), TestTokens.MEMBER_ID);
    }

    @Test
    void designatedAssignmentKeepsTokenActorAndUsesStringAssignee() {
        String body = "{\"assigneeMemberId\":\"9007199254740993\"}";
        assertThat(exchange(HttpMethod.POST, "/101/assign", body, MemberRole.MANAGER)).hasStatusOk();
        verify(useCase).assignTo(101, 9_007_199_254_740_993L, TestTokens.MEMBER_ID);
        SecurityEnvelopeAssertions.assertEnvelope(exchange(HttpMethod.POST, "/101/assign", body, MemberRole.STAFF).getResponse(),
            SecurityErrorCode.FORBIDDEN);
    }

    @Test
    void invalidRequestsUseConversationValidationCodes() {
        assertCode(exchange(HttpMethod.GET, "?assignee=OTHER", null, MemberRole.MANAGER), "SUPPORT_120");
        assertCode(exchange(HttpMethod.GET, "?page=-1", null, MemberRole.MANAGER), "SUPPORT_117");
        assertCode(exchange(HttpMethod.GET, "?size=101", null, MemberRole.MANAGER), "SUPPORT_118");
        assertCode(exchange(HttpMethod.GET, "?status=UNKNOWN", null, MemberRole.MANAGER), "SUPPORT_100");
        assertCode(exchange(HttpMethod.GET, "?category=UNKNOWN", null, MemberRole.MANAGER), "SUPPORT_100");
        assertCode(exchange(HttpMethod.GET, "?urgency=HIGH", null, MemberRole.MANAGER), "SUPPORT_100");
        assertCode(exchange(HttpMethod.GET, "/0", null, MemberRole.MANAGER), "SUPPORT_116");
        assertCode(exchange(HttpMethod.PATCH, "/101/status", "{\"status\":\"AI_ACTIVE\"}", MemberRole.MANAGER), "SUPPORT_119");
        assertCode(exchange(HttpMethod.PATCH, "/101/status", "{}", MemberRole.MANAGER), "SUPPORT_119");
        assertCode(exchange(HttpMethod.PATCH, "/101/status", "{\"status\":\"UNKNOWN\"}", MemberRole.MANAGER), "SUPPORT_100");
        assertCode(exchange(HttpMethod.POST, "/101/assign", "null", MemberRole.MANAGER), "SUPPORT_100");
        assertCode(exchange(HttpMethod.POST, "/101/assign", "[]", MemberRole.MANAGER), "SUPPORT_100");
        assertCode(exchange(HttpMethod.POST, "/101/assign", "{}", MemberRole.MANAGER), "SUPPORT_121");
        assertCode(exchange(HttpMethod.POST, "/101/assign", "{\"assigneeMemberId\":null}", MemberRole.MANAGER), "SUPPORT_121");
        assertCode(exchange(HttpMethod.POST, "/101/assign", "{\"assigneeMemberId\":\"0\"}", MemberRole.MANAGER), "SUPPORT_121");
        assertCode(exchange(HttpMethod.POST, "/101/assign", "{\"assigneeMemberId\":\"9223372036854775808\"}", MemberRole.MANAGER), "SUPPORT_121");
        assertCode(exchange(HttpMethod.POST, "/101/assign", "{\"assigneeMemberId\":123}", MemberRole.MANAGER), "SUPPORT_100");
        verifyNoInteractions(useCase);
    }

    private MvcTestResult exchange(HttpMethod method, String suffix, String body, MemberRole role) {
        var request = mvc.method(method).uri(PATH + suffix);
        if (role != null) {
            request = request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue());
        }
        if (body != null && (method == HttpMethod.POST || method == HttpMethod.PATCH)) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private static void assertCode(MvcTestResult result, String code) {
        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }
}
