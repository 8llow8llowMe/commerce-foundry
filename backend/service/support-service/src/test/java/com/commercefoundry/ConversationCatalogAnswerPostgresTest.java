package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.MessageEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.CatalogToolSelectionPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.FaqDecisionPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Language;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Query;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Resource;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Product;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SaleStatus;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 공개 상품 답변(#222)의 저장 경계와 근거 제약을 실제 PostgreSQL 에서 본다. 고객 HTTP 경로는 ConversationCatalogAnswerWebTest 가 본다. */
@SpringBootTest(classes = ConversationFaqFailureWebTest.FixtureApplication.class, properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "support.ai.enabled=true", "ai.enabled=false", "support.catalog-answer.enabled=true",
    "support.ai-feedback.enabled=true", "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
// The shared fixture excludes Feign registration for these unused clients.
@MockitoBean(types = {SupportAssignmentEligibilityClient.class, SupportAiUsageMetricsClient.class, SupportAiFailureMetricsClient.class, SupportAiUsageClient.class,
    OwnedShipmentQueryPort.class, FaqDecisionPort.class})
class ConversationCatalogAnswerPostgresTest {

    private static final long PRODUCT = 9007199254740993L;
    private static final long ADMIN = 99L;
    private static final String SOURCE_ID = "public-product:" + PRODUCT;
    private static final String QUESTION = "Which options does product id " + PRODUCT + " have?";
    private static final String ANSWER = "Product name: Linen jacket\nAvailability: Available";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ConversationWebUseCase web;
    @Autowired private ConversationAdminUseCase admin;
    @Autowired private ConversationRepository conversations;
    @Autowired private MessageRepository messages;
    @MockitoBean private CatalogToolSelectionPort selection;
    @MockitoBean private PublicCatalogEvidencePort catalog;
    @MockitoBean private ConversationEventPublishPort publisher;
    @MockitoSpyBean private ConversationCatalogFactTurnFacade facts;

    @Test
    void storedAnswerIsReadByTheCustomerTheReviewerAndResolutionAndGuardedByTheConstraint() throws Exception {
        long member = TestTokens.MEMBER_ID + 601;
        long id = open(member);
        permitProduct();
        String key = UUID.randomUUID().toString();

        var appended = web.appendWithFaq(id, member, null, key, QUESTION, true);

        assertThat(appended.faqAnswer()).isNull();
        assertThat(appended.faqNotice()).isNull();
        var answer = answerOf(id).orElseThrow();
        assertThat(answer.getContent()).isEqualTo(ANSWER);
        assertThat(answer.getSourceCustomerMessageId()).isEqualTo(Long.parseLong(appended.id()));
        assertThat(answer.getCatalogSourceId()).isEqualTo(SOURCE_ID);
        assertThat(answer.getCatalogEvidenceHash()).matches("[0-9a-f]{64}");
        verify(publisher).publish(ConversationStreamEvent.catalogAnswerCreated(id, answer.getId(), 2, MessageStatus.COMPLETED, ANSWER));

        assertThat(web.appendWithFaq(id, member, null, key, QUESTION, true)).isEqualTo(appended);
        verify(selection).select(eq(id), eq(Long.parseLong(appended.id())), any(), any());
        verify(catalog, times(3)).read(new Query(PRODUCT, Language.EN, Resource.PRODUCT));

        assertThat(web.messages(id, member, null, 0, 10).messages()).extracting(message -> message.authorType()).containsExactly("CUSTOMER", "AI");
        mvc.perform(get("/api/v1/admin/support/conversations/{id}/ai-answers", id).header(HttpHeaders.AUTHORIZATION,
                "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(ADMIN, MemberRole.STAFF).tokenValue()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.answers.length()").value(1))
            .andExpect(jsonPath("$.dataBody.answers[0].messageId").value(Long.toString(answer.getId())));
        assertThat(web.confirmResolved(id, member, null, answer.getId()).status()).isEqualTo("RESOLVED");

        String hash = answer.getCatalogEvidenceHash();
        long customerMessage = Long.parseLong(appended.id());
        assertRejected("update support.support_message set catalog_evidence_hash = null where id = ?", answer.getId());
        assertRejected("update support.support_message set catalog_source_id = null where id = ?", answer.getId());
        assertRejected("update support.support_message set shipment_answer = true where id = ?", answer.getId());
        assertRejected("update support.support_message set knowledge_document_id = 10, knowledge_revision_number = 1 where id = ?", answer.getId());
        assertRejected("update support.support_message set catalog_source_id = '" + SOURCE_ID + "', catalog_evidence_hash = '" + hash + "' where id = ?", customerMessage);
    }

    /** 근거 재확인이 끝난 뒤 저장 트랜잭션이 열리기 전에 상담원이 받는다 — 잠근 마지막 판정이 답변을 버려야 한다. */
    @Test
    void agentAcceptanceRightBeforeTheWriteDiscardsTheVerifiedAnswer() {
        long member = TestTokens.MEMBER_ID + 602;
        long id = open(member);
        permitProduct();
        doAnswer(call -> {
            Object readiness = call.callRealMethod();
            assertThat(readiness).isEqualTo(ConversationCatalogFactTurnFacade.Readiness.READY);
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            web.requestHandoff(id, member, null);
            admin.assign(id, ADMIN);
            return readiness;
        }).when(facts).assessReadiness(eq(member), any(), any());

        var appended = web.appendWithFaq(id, member, null, UUID.randomUUID().toString(), QUESTION, true);

        assertThat(appended.faqAnswer()).isNull();
        assertThat(appended.faqNotice()).isNull();
        verify(facts).lockProposalTurn(eq(member), any(), any());
        assertThat(answerOf(id)).isEmpty();
        var conversation = conversations.findById(id).orElseThrow();
        assertThat(conversation.getStatus()).isEqualTo(ConversationStatus.HUMAN_ACTIVE);
        assertThat(conversation.getAssigneeMemberId()).isEqualTo(ADMIN);
        assertThat(conversation.getLastSeq()).isOne();
        var published = ArgumentCaptor.forClass(ConversationStreamEvent.class);
        verify(publisher, atLeastOnce()).publish(published.capture());
        assertThat(published.getAllValues()).noneMatch(event -> event.authorType() == MessageAuthorType.AI);
    }

    /** 결제 · 주문 같은 사람 검토 글은 상품을 적었어도 모델 · 공개 조회 전에 걸러진다. */
    @Test
    void humanReviewContentNeverReachesTheSelection() {
        long member = TestTokens.MEMBER_ID + 603;
        long id = open(member);
        web.appendWithFaq(id, member, null, UUID.randomUUID().toString(), "Please refund product id " + PRODUCT, true);
        assertThat(conversations.findById(id).orElseThrow().getStatus()).isEqualTo(ConversationStatus.WAITING_AGENT);
        verify(selection, never()).select(anyLong(), anyLong(), any(), any());
        verify(catalog, never()).read(any());
    }

    private void permitProduct() {
        when(selection.select(anyLong(), anyLong(), any(), any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).as("모델 호출은 트랜잭션 밖이다").isFalse();
            assertThat(call.<String>getArgument(2)).doesNotContain(Long.toString(PRODUCT));
            return Optional.of("read_public_product");
        });
        when(catalog.read(any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).as("공개 조회는 트랜잭션 밖이다").isFalse();
            return new Product(SOURCE_ID, "Linen jacket", SaleStatus.ON_SALE, List.of(), List.of());
        });
    }

    private void assertRejected(String update, long messageId) {
        assertThatThrownBy(() -> jdbc.update(update, messageId)).isInstanceOf(DataIntegrityViolationException.class);
    }

    private Optional<MessageEntity> answerOf(long conversationId) {
        return messages.findAll().stream().filter(message -> message.getConversationId() == conversationId && message.getAuthorType() == MessageAuthorType.AI).findFirst();
    }

    private long open(long member) {
        return Long.parseLong(web.open(member, null, new ConversationOpenCommand(ConversationLocale.EN)).id());
    }
}
