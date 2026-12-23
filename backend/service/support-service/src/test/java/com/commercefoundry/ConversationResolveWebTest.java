package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMessageInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationStreamTicketPort;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAdminProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.guestsession.application.port.in.GuestSessionInternalUseCase;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 고객 해결 확인 API 계약 (#1783). 저장 제약 · 동시성은 PostgreSQL 시험이 본다. */
@SpringBootTest(properties =
    "spring.datasource.url=jdbc:h2:mem:conversation-resolve;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS support"
)
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ConversationResolveWebTest {
    private static final long MEMBER = TestTokens.MEMBER_ID;
    private static final long ADMIN = 77L;
    private static final String OPEN = "/api/v1/support/conversations";

    @Autowired MockMvc mvc;
    @Autowired ConversationInternalUseCase conversations;
    @Autowired ConversationMessageInternalUseCase customerMessages;
    @Autowired ConversationWebUseCase web;
    @Autowired ConversationMessageProcessor messages;
    @Autowired ConversationAdminProcessor admin;
    @Autowired GuestSessionInternalUseCase guests;
    @Autowired GuestSessionProcessor guestSessions;
    @Autowired MessageRepository messageRepository;
    @Autowired ConversationEventRepository eventRepository;
    @Autowired ConversationRepository conversationRepository;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean ConversationStreamTicketPort streamTickets;
    @MockitoBean ConversationEventPublishPort publisher;

    @BeforeEach
    void clean() {
        messageRepository.deleteAllInBatch();
        eventRepository.deleteAllInBatch();
        conversationRepository.deleteAllInBatch();
    }

    @Test
    void memberConfirmsTheLatestAnswerOnceAndCanOpenANewConversation() throws Exception {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        long answer = groundedAnswer(id, ask(id, "소재 문의"));

        for (int attempt = 0; attempt < 2; attempt++) {
            resolve(id, body(answer)).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.dataBody.id").value(String.valueOf(id))).andExpect(jsonPath("$.dataBody.status").value("RESOLVED"))
                .andExpect(jsonPath("$.dataBody.lastSeq").value(2));
        }

        assertThat(eventRepository.findByConversationIdOrderByIdAsc(id)).singleElement().satisfies(event -> {
            assertThat(event.getKind()).isEqualTo(ConversationEventKind.STATUS_CHANGED);
            assertThat(event.getFromStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
            assertThat(event.getToStatus()).isEqualTo(ConversationStatus.RESOLVED);
            assertThat(event.getActorType()).isEqualTo(ConversationActorType.CUSTOMER);
            assertThat(event.getActorMemberId()).isEqualTo(MEMBER);
        });
        verify(publisher).publish(ConversationStreamEvent.statusChanged(id, ConversationStatus.RESOLVED, 2));
        // 멱등 재요청도 같은 답변이어야 한다
        mismatch(id, body(answer + 1));

        String reopened = mvc.perform(post(OPEN).header("Authorization", bearer(MEMBER, MemberRole.CUSTOMER))
                .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("AI_ACTIVE")).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(reopened, "$.dataBody.id")).isNotEqualTo(String.valueOf(id));
    }

    /** 재문의한 대화의 어드민 상세에는 직전 대화가 이어지고, 첫 대화 · 고객 응답에는 없다 (#1783). 권한은 상세 조회와 같다. */
    @Test
    void adminDetailLinksTheConversationResolvedBeforeTheNewInquiry() throws Exception {
        String detail = "/api/v1/admin/support/conversations/{id}";
        long first = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        resolve(first, body(groundedAnswer(first, ask(first, "소재 문의")))).andExpect(status().isOk());
        long second = conversations.createForMember(MEMBER, ConversationLocale.KO).id();

        mvc.perform(get(detail, second).header("Authorization", bearer(ADMIN, MemberRole.STAFF)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.conversation.id").value(String.valueOf(second)))
            .andExpect(jsonPath("$.dataBody.previousConversation.id").isString())
            .andExpect(jsonPath("$.dataBody.previousConversation.id").value(String.valueOf(first)))
            .andExpect(jsonPath("$.dataBody.previousConversation.status.code").value("RESOLVED"))
            .andExpect(jsonPath("$.dataBody.previousConversation.messageCount").value(2))
            .andExpect(jsonPath("$..content").isEmpty());
        mvc.perform(get(detail, first).header("Authorization", bearer(ADMIN, MemberRole.STAFF)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.previousConversation").hasJsonPath())
            .andExpect(jsonPath("$.dataBody.previousConversation").value(nullValue()));

        mvc.perform(get(detail, second).header("Authorization", bearer(MEMBER, MemberRole.CUSTOMER))).andExpect(status().isForbidden());
        mvc.perform(get(detail, second)).andExpect(status().isUnauthorized());
        mvc.perform(get(OPEN + "/{id}", second).header("Authorization", bearer(MEMBER, MemberRole.CUSTOMER)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$..previousConversation").isEmpty());
    }

    @Test
    void guestConfirmsWithTheirOwnCredentialEvenWhenGuestHandoffIsOff() throws Exception {
        var guest = guests.issue();
        long id = conversations.createForGuest(guest.token(), ConversationLocale.KO).id();
        long question = customerMessages.appendForGuest(id, guest.token(), UUID.randomUUID().toString(), "소재 문의").id();
        long answer = new TransactionTemplate(transactions).execute(status -> messages.storeGroundedAi(
            messages.lockForGuest(id, guestSessions.resolveForUpdate(guest.token())), question, "합성 답변", 10, 1).id());

        mvc.perform(request(id, body(answer))).andExpect(status().isUnauthorized());
        mvc.perform(request(id, body(answer)).header("X-Support-Guest-Token", guests.issue().token())).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_010"));
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(request(id, body(answer)).header("X-Support-Guest-Token", guest.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("RESOLVED"));
        }

        assertThat(eventRepository.findByConversationIdOrderByIdAsc(id)).singleElement().satisfies(event -> {
            assertThat(event.getActorType()).isEqualTo(ConversationActorType.GUEST);
            assertThat(event.getActorMemberId()).isNull();
        });
        verify(publisher).publish(ConversationStreamEvent.statusChanged(id, ConversationStatus.RESOLVED, 2));
    }

    @Test
    void onlyTheOwnerCanConfirm() throws Exception {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        long answer = groundedAnswer(id, ask(id, "소재 문의"));

        mvc.perform(request(id, body(answer)).header("Authorization", bearer(MEMBER + 1, MemberRole.CUSTOMER)))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_010"));
        for (MemberRole role : MemberRole.OPERATOR_ROLES) {
            mvc.perform(request(id, body(answer)).header("Authorization", bearer(MEMBER, role))).andExpect(status().isForbidden());
        }
        assertUnchanged(id);
    }

    @Test
    void waitingAssignedAndOperatorEndedConversationsAreRejectedBeforeTheAnswerCheck() throws Exception {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        long answer = groundedAnswer(id, ask(id, "소재 문의"));

        web.requestHandoff(id, MEMBER, null);
        notAllowed(id, answer);
        admin.assign(id, ADMIN, Instant.now());
        notAllowed(id, answer);
        admin.changeStatus(id, ConversationStatus.RESOLVED, ADMIN, Instant.now());
        notAllowed(id, answer);
        notAllowed(id, answer + 1);

        long closed = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        long closedAnswer = groundedAnswer(closed, ask(closed, "소재 문의"));
        web.requestHandoff(closed, MEMBER, null);
        admin.changeStatus(closed, ConversationStatus.CLOSED, ADMIN, Instant.now());
        notAllowed(closed, closedAnswer);
    }

    @Test
    void onlyTheLastPublicAnswerCanBeConfirmed() throws Exception {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        mismatch(id, body(1)); // 답변 없음
        long question = ask(id, "소재 문의");
        mismatch(id, body(question)); // 고객 메시지
        long first = groundedAnswer(id, question);
        long nextQuestion = ask(id, "세탁 문의");
        mismatch(id, body(first)); // 새 질문 뒤
        groundedAnswer(id, nextQuestion);
        mismatch(id, body(first)); // 지난 답변
        long unpublished = messageRepository.findById(internalAnswer(id, ask(id, "배송 문의"))).orElseThrow().getId();
        mismatch(id, body(unpublished)); // 고객에게 공개되지 않은 내부 답변
        assertUnchanged(id);

        // 회원 배송 답변은 근거 문서 없이도 공개 답변이다
        long shipmentQuestion = ask(id, "배송 문의");
        long shipment = new TransactionTemplate(transactions).execute(status ->
            messages.storeShipmentAnswer(messages.lockForMember(id, MEMBER), shipmentQuestion, "합성 배송 안내").id());
        resolve(id, body(shipment)).andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("RESOLVED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"answerMessageId\":null}", "{\"answerMessageId\":\"\"}", "{\"answerMessageId\":\"0\"}",
        "{\"answerMessageId\":\"-1\"}", "{\"answerMessageId\":\"abc\"}", "{\"answerMessageId\":\"9223372036854775808\"}"})
    void missingOrMalformedAnswerIdsUseTheFieldCode(String body) throws Exception {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();

        resolve(id, body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_133"))
            .andExpect(jsonPath("$.dataHeader.fieldErrors[0].field").value("answerMessageId"));
        assertUnchanged(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "{", "{\"answerMessageId\":1}", "{\"answerMessageId\":{}}"})
    void unreadableBodiesAreInvalidRequests(String body) throws Exception {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();

        resolve(id, body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_100"));
        assertUnchanged(id);
    }

    @Test
    void operatorScreensReadAResolutionWithoutAnAssignee() throws Exception {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        resolve(id, body(groundedAnswer(id, ask(id, "소재 문의")))).andExpect(status().isOk());
        String path = "/api/v1/admin/support/conversations";
        String operator = bearer(ADMIN, MemberRole.OWNER);

        mvc.perform(get(path).param("status", "RESOLVED").header("Authorization", operator)).andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.contents[0].id").value(String.valueOf(id)))
            .andExpect(jsonPath("$.dataBody.contents[0].assigneeMemberId").value(nullValue()))
            .andExpect(jsonPath("$.dataBody.contents[0].handoffRequestedAt").value(nullValue()));
        mvc.perform(get(path + "/" + id).header("Authorization", operator)).andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.conversation.status.code").value("RESOLVED"))
            .andExpect(jsonPath("$.dataBody.conversation.assigneeMemberId").value(nullValue()))
            .andExpect(jsonPath("$.dataBody.events[0].actorType.code").value("CUSTOMER"));
        // 같은 상태 요청은 무변경, 해결 뒤 종료 · 배정은 상담원 해결과 같이 거절된다
        mvc.perform(patch(path + "/" + id + "/status").header("Authorization", operator).contentType(MediaType.APPLICATION_JSON)
            .content("{\"status\":\"RESOLVED\"}")).andExpect(status().isOk());
        mvc.perform(patch(path + "/" + id + "/status").header("Authorization", operator).contentType(MediaType.APPLICATION_JSON)
            .content("{\"status\":\"CLOSED\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_020"));
        mvc.perform(post(path + "/" + id + "/assign").header("Authorization", operator))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_021"));
        assertThat(eventRepository.count()).isEqualTo(1);
    }

    private long ask(long id, String content) {
        return customerMessages.appendForMember(id, MEMBER, UUID.randomUUID().toString(), content).id();
    }

    private long groundedAnswer(long id, long questionId) {
        return new TransactionTemplate(transactions).execute(status ->
            messages.storeGroundedAi(messages.lockForMember(id, MEMBER), questionId, "합성 답변", 10, 1).id());
    }

    private long internalAnswer(long id, long questionId) {
        return new TransactionTemplate(transactions).execute(status -> messages.appendAiForMember(id, MEMBER, questionId, "합성 내부 답변").id());
    }

    private void notAllowed(long id, long answer) throws Exception {
        long events = eventRepository.count();
        resolve(id, body(answer)).andExpect(status().isConflict()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_020"));
        assertThat(eventRepository.count()).isEqualTo(events);
    }

    private void mismatch(long id, String body) throws Exception {
        resolve(id, body).andExpect(status().isConflict()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_025"));
    }

    private void assertUnchanged(long id) {
        assertThat(conversationRepository.findById(id).orElseThrow().getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(eventRepository.count()).isZero();
        verify(publisher, never()).publish(any());
    }

    private ResultActions resolve(long id, String body) throws Exception {
        return mvc.perform(request(id, body).header("Authorization", bearer(MEMBER, MemberRole.CUSTOMER)));
    }

    private static MockHttpServletRequestBuilder request(long id, String body) {
        return post(OPEN + "/" + id + "/resolve").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String body(long answer) {
        return "{\"answerMessageId\":\"" + answer + "\"}";
    }

    private static String bearer(long id, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(id, role).tokenValue();
    }
}
