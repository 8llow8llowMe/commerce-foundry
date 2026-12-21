package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.SupportAdminAuditProcessor;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.CsMessageFeedbackAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort.Page;
import com.commercefoundry.domainlayer.conversation.application.port.out.MessageRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery.Cursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.MessageQueryResult;
import com.commercefoundry.domainlayer.conversation.application.service.CsMessageFeedbackAdminFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackAdminProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 운영자 AI 답변 피드백 어드민 API(#472) 슬라이스 — 실제 Facade · Processor · Presenter · 예외 처리에 저장소 포트만 가짜로 둔다.
 * 권한(CS_MANAGE · CS_READ), 상태 코드별 응답 봉투 · 본문 모양, {@code no-store}, 필드별 검증 코드를 본다. 테스트 값은 모두 합성이다.
 */
@WebMvcTest(controllers = CsMessageFeedbackAdminController.class, properties = "support.ai-feedback.enabled=true")
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class, CsMessageFeedbackAdminFacade.class,
    CsMessageFeedbackAdminProcessor.class, CsMessageFeedbackProcessor.class, CsMessageFeedbackAdminPresenter.class, SupportAdminAuditProcessor.class})
class CsMessageFeedbackAdminControllerTest {

    private static final String CREATE = "/api/v1/admin/support/conversations/101/messages/201/feedback";
    private static final String LIST = "/api/v1/admin/support/message-feedbacks";
    private static final String SUMMARY = "/api/v1/admin/support/feedback/summary";
    private static final String AI_ANSWERS = "/api/v1/admin/support/conversations/101/ai-answers";
    private static final String PERIOD = "?from=2026-12-01&to=2026-12-02";
    private static final Instant STORED_AT = Instant.parse("2026-12-01T03:00:00.000001Z");
    private static final String WRONG_ANSWER = "{\"reason\":\"WRONG_ANSWER\",\"memo\":\"환불 기간 010-1234-5678 잘못 안내\"}";

    @Autowired MockMvcTester mvc;
    @MockitoBean CsMessageFeedbackRepositoryPort feedbacks;
    @MockitoBean MessageRepositoryPort messages;
    @MockitoBean ConversationRepositoryPort conversations;
    @MockitoBean SnowflakeIdGenerator ids;

    @BeforeEach
    void stubs() {
        given(ids.generateId()).willReturn(9_007_199_254_740_993L);
        given(feedbacks.findForImprovement(any())).willReturn(new Page(List.of(), null));
        given(feedbacks.countByReason(any())).willReturn(List.of());
        given(feedbacks.countAll(any())).willReturn(new CsMessageFeedbackCountQueryResult(0, 0));
        conversationWithLastSeq(0);
    }

    @ParameterizedTest
    @CsvSource({"POST, " + CREATE, "GET, " + LIST + PERIOD, "GET, " + SUMMARY + PERIOD, "GET, " + AI_ANSWERS})
    void everyHandlerRejectsAnonymousAndCustomer(String method, String uri) {
        assertThat(exchange(HttpMethod.valueOf(method), uri, WRONG_ANSWER, null)).hasStatus(401);
        assertThat(exchange(HttpMethod.valueOf(method), uri, WRONG_ANSWER, MemberRole.CUSTOMER)).hasStatus(403);
        verifyNoInteractions(feedbacks, messages, conversations);
    }

    @Test
    void staffMayReadButNotCreate() {
        SecurityEnvelopeAssertions.assertEnvelope(exchange(HttpMethod.POST, CREATE, WRONG_ANSWER, MemberRole.STAFF).getResponse(),
            SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(messages);
        assertThat(exchange(HttpMethod.GET, LIST + PERIOD, null, MemberRole.STAFF)).hasStatusOk();
        assertThat(exchange(HttpMethod.GET, SUMMARY + PERIOD, null, MemberRole.STAFF)).hasStatusOk();
        assertThat(exchange(HttpMethod.GET, AI_ANSWERS, null, MemberRole.STAFF)).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    void aiAnswerPageHasStringIdsStoredContentsAndOnlyTheCallersOwnFeedback(MemberRole role) {
        conversationWithLastSeq(6);
        given(messages.findByConversationIdAndAuthorTypeInSequenceRange(101, MessageAuthorType.AI, 1, 6, 2)).willReturn(List.of(
            new MessageQueryResult(new Message(202, 101, 2, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, "저장된 [EMAIL] 답변", 201L),
                STORED_AT),
            new MessageQueryResult(new Message(204, 101, 4, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, "교환 안내", 203L), STORED_AT)));
        given(feedbacks.findByMessageIdsAndReviewerMemberId(anyCollection(), eq(TestTokens.MEMBER_ID))).willReturn(List.of(new CsMessageFeedbackQueryResult(
            new CsMessageFeedback(905, 101, 202, TestTokens.MEMBER_ID, CsMessageFeedbackReason.NO_EVIDENCE, "합성 메모"), STORED_AT)));

        var result = exchange(HttpMethod.GET, AI_ANSWERS + "?cursor=1&size=1", null, role);

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody").asMap().containsOnlyKeys("answers", "hasNext", "nextCursor")
            .containsEntry("hasNext", true).containsEntry("nextCursor", 2);
        body.extractingPath("$.dataBody.answers").asArray().hasSize(1);
        body.extractingPath("$.dataBody.answers[0]").asMap()
            .containsOnlyKeys("messageId", "seq", "sourceCustomerMessageId", "content", "createdAt", "myFeedback")
            .containsEntry("messageId", "202").containsEntry("seq", 2).containsEntry("sourceCustomerMessageId", "201")
            .containsEntry("content", "저장된 [EMAIL] 답변").containsEntry("createdAt", STORED_AT.toString());
        body.extractingPath("$.dataBody.answers[0].myFeedback").asMap().containsOnlyKeys("feedbackId", "reason", "memo", "createdAt")
            .containsEntry("feedbackId", "905").containsEntry("memo", "합성 메모").containsEntry("createdAt", STORED_AT.toString());
        body.extractingPath("$.dataBody.answers[0].myFeedback.reason").asMap().containsOnlyKeys("code", "name", "description")
            .containsEntry("code", "NO_EVIDENCE");
        verify(feedbacks).findByMessageIdsAndReviewerMemberId(List.of(202L), TestTokens.MEMBER_ID);
    }

    @Test
    void aiAnswerWithoutTheCallersFeedbackHasANullMyFeedback() {
        conversationWithLastSeq(2);
        given(messages.findByConversationIdAndAuthorTypeInSequenceRange(101, MessageAuthorType.AI, 0, 2, 21)).willReturn(List.of(new MessageQueryResult(
            new Message(202, 101, 2, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, "합성 답변", 201L), STORED_AT)));
        given(feedbacks.findByMessageIdsAndReviewerMemberId(anyCollection(), eq(TestTokens.MEMBER_ID))).willReturn(List.of());

        var body = assertThat(exchange(HttpMethod.GET, AI_ANSWERS, null, MemberRole.STAFF)).hasStatusOk().bodyJson();

        body.extractingPath("$.dataBody.hasNext").isEqualTo(false);
        body.extractingPath("$.dataBody.nextCursor").isEqualTo(2);
        body.extractingPath("$.dataBody.answers[0].myFeedback").isNull();
    }

    @Test
    void invalidAiAnswerRequestsUseTheAdminMessageListCodes() {
        conversationWithLastSeq(6);
        assertError(exchange(HttpMethod.GET, AI_ANSWERS + "?size=0", null, MemberRole.STAFF), 400, "SUPPORT_115");
        assertError(exchange(HttpMethod.GET, AI_ANSWERS + "?size=101", null, MemberRole.STAFF), 400, "SUPPORT_115");
        assertMalformedParameter(exchange(HttpMethod.GET, AI_ANSWERS + "?size=many", null, MemberRole.STAFF), "SUPPORT_100", "size");
        assertError(exchange(HttpMethod.GET, AI_ANSWERS + "?cursor=-1", null, MemberRole.STAFF), 400, "SUPPORT_114");
        assertError(exchange(HttpMethod.GET, AI_ANSWERS + "?cursor=7", null, MemberRole.STAFF), 400, "SUPPORT_114");
        assertError(exchange(HttpMethod.GET, AI_ANSWERS + "?cursor=next", null, MemberRole.STAFF), 400, "SUPPORT_100");
        assertError(exchange(HttpMethod.GET, "/api/v1/admin/support/conversations/0/ai-answers", null, MemberRole.STAFF), 400, "SUPPORT_116");
        assertError(exchange(HttpMethod.GET, "/api/v1/admin/support/conversations/x/ai-answers", null, MemberRole.STAFF), 400, "SUPPORT_100");
        verifyNoInteractions(messages, feedbacks);

        given(conversations.findById(101)).willReturn(Optional.empty());
        assertError(exchange(HttpMethod.GET, AI_ANSWERS, null, MemberRole.STAFF), 404, "SUPPORT_010");
        verifyNoInteractions(messages, feedbacks);
    }

    @Test
    void managerCreatesWith201AndTheStoredMaskedReceipt() {
        aiMessageExists();
        given(feedbacks.findByMessageIdAndReviewerMemberId(201, TestTokens.MEMBER_ID)).willReturn(Optional.empty());
        given(feedbacks.insertAndFlush(any())).willAnswer(call -> new CsMessageFeedbackQueryResult(call.getArgument(0), STORED_AT));

        var result = exchange(HttpMethod.POST, CREATE, WRONG_ANSWER, MemberRole.MANAGER);

        assertThat(result).hasStatus(201).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody").asMap()
            .containsOnlyKeys("feedbackId", "conversationId", "messageId", "reason", "memo", "createdAt", "created")
            .containsEntry("feedbackId", "9007199254740993").containsEntry("conversationId", "101").containsEntry("messageId", "201")
            .containsEntry("memo", "환불 기간 [PHONE] 잘못 안내").containsEntry("createdAt", STORED_AT.toString()).containsEntry("created", true);
        body.extractingPath("$.dataBody.reason").asMap().containsEntry("code", "WRONG_ANSWER").containsEntry("name", "잘못된 답변").containsKey("description");
        verify(feedbacks).insertAndFlush(new CsMessageFeedback(9_007_199_254_740_993L, 101, 201, TestTokens.MEMBER_ID, CsMessageFeedbackReason.WRONG_ANSWER,
            "환불 기간 [PHONE] 잘못 안내"));
    }

    @Test
    void sameFeedbackAgainIs200WithTheExistingRowAndDifferentIs409() {
        aiMessageExists();
        given(feedbacks.findByMessageIdAndReviewerMemberId(201, TestTokens.MEMBER_ID)).willReturn(Optional.of(new CsMessageFeedbackQueryResult(
            new CsMessageFeedback(555, 101, 201, TestTokens.MEMBER_ID, CsMessageFeedbackReason.WRONG_ANSWER, "환불 기간 [PHONE] 잘못 안내"), STORED_AT)));

        var replay = exchange(HttpMethod.POST, CREATE, WRONG_ANSWER, MemberRole.MANAGER);
        assertThat(replay).hasStatus(200).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(replay).bodyJson().extractingPath("$.dataBody.created").isEqualTo(false);
        assertThat(replay).bodyJson().extractingPath("$.dataBody.feedbackId").isEqualTo("555");

        var conflict = exchange(HttpMethod.POST, CREATE, "{\"reason\":\"NO_EVIDENCE\"}", MemberRole.MANAGER);
        assertError(conflict, 409, "SUPPORT_031");
    }

    @Test
    void targetOutsideTheConversationIs404() {
        given(messages.existsByIdAndConversationIdAndAuthorType(201, 101, MessageAuthorType.AI)).willReturn(false);

        assertError(exchange(HttpMethod.POST, CREATE, WRONG_ANSWER, MemberRole.MANAGER), 404, "SUPPORT_030");
        assertError(exchange(HttpMethod.POST, "/api/v1/admin/support/conversations/101/messages/0/feedback", WRONG_ANSWER, MemberRole.MANAGER),
            404, "SUPPORT_030");
        verifyNoInteractions(feedbacks);
    }

    @Test
    void invalidCreateRequestsUseFieldCodes() {
        aiMessageExists();
        assertError(exchange(HttpMethod.POST, CREATE, "{}", MemberRole.MANAGER), 400, "SUPPORT_125");
        assertError(exchange(HttpMethod.POST, CREATE, "{\"reason\":null}", MemberRole.MANAGER), 400, "SUPPORT_125");
        assertError(exchange(HttpMethod.POST, CREATE, "{\"reason\":\"OTHER\"}", MemberRole.MANAGER), 400, "SUPPORT_125");
        assertError(exchange(HttpMethod.POST, CREATE, "{\"reason\":\"wrong_answer\"}", MemberRole.MANAGER), 400, "SUPPORT_125");
        assertError(exchange(HttpMethod.POST, CREATE, "{\"reason\":\"WRONG_ANSWER\",\"memo\":\"" + "x".repeat(1_001) + "\"}", MemberRole.MANAGER),
            400, "SUPPORT_126");
        // 원문은 1000자 안이지만 마스킹 · 정리 뒤 500자를 넘는다
        assertError(exchange(HttpMethod.POST, CREATE, "{\"reason\":\"WRONG_ANSWER\",\"memo\":\"" + "x".repeat(501) + "\"}", MemberRole.MANAGER),
            400, "SUPPORT_126");
        assertError(exchange(HttpMethod.POST, "/api/v1/admin/support/conversations/0/messages/201/feedback", WRONG_ANSWER, MemberRole.MANAGER),
            400, "SUPPORT_116");
        assertMalformedParameter(exchange(HttpMethod.POST, "/api/v1/admin/support/conversations/101/messages/x/feedback", WRONG_ANSWER, MemberRole.MANAGER),
            "SUPPORT_100", "messageId");
        assertError(exchange(HttpMethod.POST, CREATE, "{\"reason\":", MemberRole.MANAGER), 400, "SUPPORT_100");
        assertError(exchange(HttpMethod.POST, CREATE, "{\"reason\":{}}", MemberRole.MANAGER), 400, "SUPPORT_100");
        verifyNoInteractions(feedbacks);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    void improvementPageHasStringIdsStoredContentsAndAnOpaqueCursor(MemberRole role) {
        var row = new CsMessageFeedbackQueryResult(new CsMessageFeedback(902, 101, 201, 77, CsMessageFeedbackReason.POLICY_VIOLATION, "합성 메모"),
            STORED_AT);
        given(feedbacks.findForImprovement(any())).willReturn(new Page(List.of(row), new Cursor(STORED_AT, 902)));
        given(messages.findByIdsAndAuthorType(anyCollection(), any())).willReturn(List.of(
            new Message(201, 101, 2, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, "저장된 [EMAIL] 답변", 1L)));

        var result = exchange(HttpMethod.GET, LIST + PERIOD + "&size=1", null, role);

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody").asMap().containsOnlyKeys("items", "nextCursor")
            .containsEntry("nextCursor", new CsMessageFeedbackImprovementCursor(STORED_AT, 902).encode());
        body.extractingPath("$.dataBody.items[0]").asMap()
            .containsOnlyKeys("feedbackId", "conversationId", "messageId", "reason", "memo", "createdAt", "messageContent")
            .containsEntry("feedbackId", "902").containsEntry("conversationId", "101").containsEntry("messageId", "201")
            .containsEntry("memo", "합성 메모").containsEntry("messageContent", "저장된 [EMAIL] 답변");
        body.extractingPath("$.dataBody.items[0].reason.code").isEqualTo("POLICY_VIOLATION");
    }

    @Test
    void invalidListRequestsUseFieldCodes() {
        assertError(exchange(HttpMethod.GET, LIST + "?from=2026-12-01", null, MemberRole.STAFF), 400, "SUPPORT_127");
        assertError(exchange(HttpMethod.GET, LIST + "?from=2026-12-1&to=2026-12-02", null, MemberRole.STAFF), 400, "SUPPORT_127");
        assertError(exchange(HttpMethod.GET, LIST + "?from=2026-12-02&to=2026-12-02", null, MemberRole.STAFF), 400, "SUPPORT_127");
        assertError(exchange(HttpMethod.GET, LIST + "?from=2026-01-01&to=2026-04-04", null, MemberRole.STAFF), 400, "SUPPORT_127");
        assertError(exchange(HttpMethod.GET, LIST + PERIOD + "&size=0", null, MemberRole.STAFF), 400, "SUPPORT_128");
        assertError(exchange(HttpMethod.GET, LIST + PERIOD + "&size=101", null, MemberRole.STAFF), 400, "SUPPORT_128");
        assertMalformedParameter(exchange(HttpMethod.GET, LIST + PERIOD + "&size=many", null, MemberRole.STAFF), "SUPPORT_128", "size");
        assertError(exchange(HttpMethod.GET, LIST + PERIOD + "&cursor=broken", null, MemberRole.STAFF), 400, "SUPPORT_129");
        String otherPeriod = new CsMessageFeedbackImprovementCursor(Instant.parse("2026-12-05T00:00:00Z"), 5).encode();
        assertError(exchange(HttpMethod.GET, LIST + PERIOD + "&cursor=" + otherPeriod, null, MemberRole.STAFF), 400, "SUPPORT_129");
        assertError(exchange(HttpMethod.GET, SUMMARY + "?to=2026-12-02", null, MemberRole.STAFF), 400, "SUPPORT_127");
        assertMalformedParameter(exchange(HttpMethod.GET, SUMMARY + "?from=bad&to=2026-12-02", null, MemberRole.STAFF), "SUPPORT_127", "from");
        assertError(exchange(HttpMethod.GET, SUMMARY + "?from=2026-12-03&to=2026-12-02", null, MemberRole.STAFF), 400, "SUPPORT_127");
        verifyNoInteractions(messages);
    }

    @Test
    void summaryListsEveryReasonInEnumOrderWithTheRequestedDates() {
        given(feedbacks.countByReason(any())).willReturn(List.of(
            new CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason.NO_EVIDENCE, 3, 2),
            new CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason.WRONG_ANSWER, 1, 1)));
        given(feedbacks.countAll(any())).willReturn(new CsMessageFeedbackCountQueryResult(4, 2));

        var result = exchange(HttpMethod.GET, SUMMARY + PERIOD, null, MemberRole.MANAGER);

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody").asMap().containsOnlyKeys("from", "to", "zone", "reasons", "flaggedMessageCount", "feedbackCount")
            .containsEntry("from", "2026-12-01").containsEntry("to", "2026-12-02").containsEntry("zone", "Asia/Seoul")
            .containsEntry("flaggedMessageCount", 2).containsEntry("feedbackCount", 4);
        body.extractingPath("$.dataBody.reasons[*].reason.code").asArray().containsExactly("WRONG_ANSWER", "NO_EVIDENCE", "POLICY_VIOLATION");
        body.extractingPath("$.dataBody.reasons[*].flaggedMessageCount").asArray().containsExactly(1, 2, 0);
        body.extractingPath("$.dataBody.reasons[*].feedbackCount").asArray().containsExactly(1, 3, 0);
    }

    @Test
    void storageFailuresOfTheReadsAre503() {
        given(feedbacks.findForImprovement(any())).willThrow(new DataAccessResourceFailureException("synthetic"));
        given(feedbacks.countAll(any())).willThrow(new DataAccessResourceFailureException("synthetic"));

        assertError(exchange(HttpMethod.GET, LIST + PERIOD, null, MemberRole.STAFF), 503, "SUPPORT_504");
        assertError(exchange(HttpMethod.GET, SUMMARY + PERIOD, null, MemberRole.STAFF), 503, "SUPPORT_504");
        given(conversations.findById(101)).willThrow(new DataAccessResourceFailureException("synthetic"));
        assertError(exchange(HttpMethod.GET, AI_ANSWERS, null, MemberRole.STAFF), 503, "SUPPORT_504");
    }

    @Test
    void insertRaceLoserReplaysTheWinner() {
        aiMessageExists();
        var winner = new CsMessageFeedbackQueryResult(
            new CsMessageFeedback(556, 101, 201, TestTokens.MEMBER_ID, CsMessageFeedbackReason.WRONG_ANSWER, "환불 기간 [PHONE] 잘못 안내"), STORED_AT);
        given(feedbacks.findByMessageIdAndReviewerMemberId(201, TestTokens.MEMBER_ID)).willReturn(Optional.empty(), Optional.of(winner));
        given(feedbacks.insertAndFlush(any())).willThrow(new ConversationException(ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT));

        var result = exchange(HttpMethod.POST, CREATE, WRONG_ANSWER, MemberRole.MANAGER);

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.dataBody.feedbackId").isEqualTo("556");
    }

    private void conversationWithLastSeq(long lastSeq) {
        given(conversations.findById(101)).willReturn(Optional.of(new Conversation(101, 5L, null, ConversationLocale.KO, ConversationChannel.WEB,
            ConversationStatus.AI_ACTIVE, lastSeq, 0L)));
    }

    private void aiMessageExists() {
        given(messages.existsByIdAndConversationIdAndAuthorType(201, 101, MessageAuthorType.AI)).willReturn(true);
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
        assertThat(result).hasStatus(status).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private static void assertMalformedParameter(MvcTestResult result, String code, String field) {
        assertError(result, 400, code);
        String message = "%s 파라미터 형식이 올바르지 않습니다.".formatted(field);
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataHeader.success").isEqualTo(false);
        body.extractingPath("$.dataHeader.resultMessage").isEqualTo(message);
        body.extractingPath("$.dataHeader.fieldErrors").asArray().hasSize(1);
        body.extractingPath("$.dataHeader.fieldErrors[0]").asMap().containsOnlyKeys("code", "field", "message")
            .containsEntry("code", code).containsEntry("field", field).containsEntry("message", message);
    }
}
