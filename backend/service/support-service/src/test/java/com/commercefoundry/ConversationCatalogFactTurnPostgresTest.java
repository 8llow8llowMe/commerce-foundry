package com.commercefoundry;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiToolCall;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAiMessageInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Language;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Query;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Resource;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Cell;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Column;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Missing;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Product;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Row;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SaleStatus;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SizeChart;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Unit;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade.ApprovedProduct;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade.Proposal;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade.Readiness;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationCatalogFactTurnProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.guestsession.application.exception.GuestSessionException;
import com.commercefoundry.domainlayer.guestsession.application.port.in.GuestSessionInternalUseCase;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "support.ai.enabled=false", "ai.enabled=false",
    "support.shipment-answer.enabled=false", "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class ConversationCatalogFactTurnPostgresTest {

    private static final AtomicLong NEXT_MEMBER = new AtomicLong(41L);
    private static final long PRODUCT = 9007199254740993L;
    private static final long ADMIN = 99L;
    private static final Query PRODUCT_QUERY = new Query(PRODUCT, Language.EN, Resource.PRODUCT);
    private static final String SOURCE_ID = "public-product:" + PRODUCT;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String QUESTION = "What size is this?";
    private static final AiToolCall CALL = new AiToolCall("synthetic-call", "read_public_product", "{\"productId\":\"" + PRODUCT + "\"}");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    private final long member = NEXT_MEMBER.getAndIncrement();

    @Autowired private ConversationCatalogFactTurnFacade facts;
    @Autowired private ConversationWebUseCase web;
    @Autowired private ConversationAdminUseCase admin;
    @Autowired private ConversationAiMessageInternalUseCase aiMessages;
    @Autowired private ConversationCatalogFactTurnProcessor turns;
    @Autowired private ConversationMessageProcessor messages;
    @Autowired private MessageRepository storedMessages;
    @Autowired private GuestSessionInternalUseCase guestSessions;
    @Autowired private GuestSessionProcessor guests;
    @Autowired private PlatformTransactionManager transactions;
    @MockitoBean private PublicCatalogEvidencePort catalog;
    @MockitoBean private ConversationEventPublishPort publisher;

    @Test
    void sameMemberTurnAndStableFactsReturnEvidenceWithoutWritingAndReplayDoesNotReadAgain() {
        long id = open(member, null);
        String key = UUID.randomUUID().toString();
        var write = append(id, member, null, key, QUESTION);
        when(catalog.read(PRODUCT_QUERY)).thenAnswer(ignored -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return product("Synthetic name");
        });

        var read = facts.read(member, null, write, approve(write), CALL).orElseThrow();
        assertThat(read.callId()).isEqualTo(CALL.id());
        assertThat(read.error()).isFalse();
        assertThat(JSON.readTree(read.content()).path("sourceId").stringValue()).isEqualTo(SOURCE_ID);

        var replay = append(id, member, null, key, QUESTION);
        assertThat(replay.inserted()).isFalse();
        assertThat(facts.read(member, null, replay, approve(replay), CALL)).isEmpty();
        assertThat(storedMessages.findAll()).filteredOn(m -> m.getConversationId() == id)
            .extracting(m -> m.getId()).containsExactly(write.message().id());
        verifyNoInteractions(publisher);
        verify(catalog, times(2)).read(PRODUCT_QUERY);
    }

    @Test
    void wrongOwnerWrongApprovalUnregisteredToolAndFalseProductNeverReachCatalog() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        var approved = approve(write);
        assertThat(facts.read(member + 1, null, write, approved, CALL)).isEmpty();
        assertThat(facts.read(member, null, write, null, CALL)).isEmpty();
        assertThat(facts.read(member, null, write, new ApprovedProduct(id + 1, write.message().id(), PRODUCT), CALL)).isEmpty();
        assertThat(facts.read(member, null, write, new ApprovedProduct(id, write.message().id() + 1, PRODUCT), CALL)).isEmpty();
        assertThat(facts.read(member, null, write, approved, new AiToolCall("fake", "read_order", CALL.argumentsJson()))).isEmpty();
        assertThat(facts.read(member, null, write, approved, new AiToolCall("fake", CALL.name(), "{\"productId\":\"3\"}"))).isEmpty();
        verifyNoInteractions(catalog, publisher);
    }

    @Test
    void sourceMessageIdAndSequenceMustReferToTheSamePersistedTurn() {
        long id = open(member, null);
        String key = UUID.randomUUID().toString();
        var old = append(id, member, null, key, QUESTION);
        var active = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        var source = active.message();
        var forged = new MessageAppendInfo(new MessageInfo(old.message().id(), id, source.seq(),
            source.authorType(), source.status(), source.content()), true, active.conversationVersion(), false);

        assertThat(facts.read(member, null, old, approve(old), CALL)).isEmpty();
        assertThat(facts.read(member, null, forged, approve(forged), CALL)).isEmpty();
        verifyNoInteractions(catalog, publisher);
    }

    @Test
    void humanReviewClassificationBlocksReadBeforeAnyExternalCall() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), "Please refund my order.");
        assertThat(facts.read(member, null, write, approve(write), CALL)).isEmpty();
        verifyNoInteractions(catalog, publisher);
    }

    /** 저장 본문은 [CARD] 로 가려져 규칙 분류가 못 보지만, 마스킹 전 원문 판정(#471)이 공개 조회를 막는다. 카드 값은 합성 테스트 번호다. */
    @Test
    void sensitiveRawContentBlocksReadEvenAfterMasking() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), "What size is this? My card number is 4012888888881881");
        assertThat(write.sensitiveContent()).isTrue();
        assertThat(write.message().content()).doesNotContain("4012888888881881");
        assertThat(facts.read(member, null, write, approve(write), CALL)).isEmpty();
        verifyNoInteractions(catalog, publisher);
    }

    @Test
    void returnedAiActiveStateDoesNotReviveAnEarlierTurnVersion() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        web.requestHandoff(id, member, null);
        assertThat(web.cancelHandoff(id, member, null).status()).isEqualTo("AI_ACTIVE");
        clearInvocations(publisher);
        assertThat(facts.read(member, null, write, approve(write), CALL)).isEmpty();
        verifyNoInteractions(catalog, publisher);
    }

    @Test
    void openCallerTransactionIsRejectedBeforeReadingThePublicSource() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(tx -> facts.read(member, null, write, approve(write), CALL)))
            .isInstanceOf(IllegalTransactionStateException.class);
        verifyNoInteractions(catalog, publisher);
    }

    @ParameterizedTest
    @EnumSource(Missing.class)
    void missingOrUnavailableEvidenceNeverProducesAnAcceptedResult(Missing missing) {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        when(catalog.read(PRODUCT_QUERY)).thenReturn(missing);
        assertThat(facts.read(member, null, write, approve(write), CALL)).isEmpty();
        verify(catalog).read(PRODUCT_QUERY);
        verifyNoInteractions(publisher);
    }

    @Test
    void sourceWithWrongProductIsRejectedBeforeRevalidation() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        when(catalog.read(PRODUCT_QUERY)).thenReturn(new Product("public-product:22", "Wrong product", SaleStatus.ON_SALE, List.of(), List.of()));
        assertThat(facts.read(member, null, write, approve(write), CALL)).isEmpty();
        verify(catalog).read(PRODUCT_QUERY);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void changedFactsOrLostPublicVisibilityOnSecondReadSuppressesTheFirstResult(boolean remainsPublic) {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        PublicCatalogEvidence changed = remainsPublic ? product("new name") : Missing.NOT_PUBLIC_OR_MISSING;
        when(catalog.read(PRODUCT_QUERY)).thenReturn(product("old name"), changed);
        assertThat(facts.read(member, null, write, approve(write), CALL)).isEmpty();
        verify(catalog, times(2)).read(PRODUCT_QUERY);
        verifyNoInteractions(publisher);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void agentAcceptanceDuringEitherReadDiscardsEvidence(int pausedRead) throws Exception {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var reads = new AtomicInteger();
        when(catalog.read(PRODUCT_QUERY)).thenAnswer(ignored -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if (reads.incrementAndGet() == pausedRead) {
                entered.countDown();
                assertThat(release.await(10, SECONDS)).isTrue();
            }
            return product("stable evidence");
        });

        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = worker.submit(() -> facts.read(member, null, write, approve(write), CALL));
            try {
                assertThat(entered.await(10, SECONDS)).isTrue();
                web.requestHandoff(id, member, null);
                assertThat(admin.assign(id, ADMIN).conversation().status().code()).isEqualTo("HUMAN_ACTIVE");
                clearInvocations(publisher);
            } finally {
                release.countDown();
            }
            assertThat(result.get(10, SECONDS)).isEmpty();
        }
        verify(catalog, times(pausedRead)).read(PRODUCT_QUERY);
        verifyNoInteractions(publisher);
        assertThat(storedMessages.findAll()).filteredOn(m -> m.getConversationId() == id)
            .extracting(m -> m.getId()).containsExactly(write.message().id());
    }

    @Test
    void nextCustomerMessageDuringRevalidationSuppressesEvidence() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        when(catalog.read(PRODUCT_QUERY)).thenReturn(product("stable")).thenAnswer(ignored -> {
            append(id, member, null, UUID.randomUUID().toString(), "Another question");
            return product("stable");
        });
        assertThat(facts.read(member, null, write, approve(write), CALL)).isEmpty();
        verify(catalog, times(2)).read(PRODUCT_QUERY);
        verifyNoInteractions(publisher);
    }

    @Test
    void guestTokenIsRecheckedAndMemberIdDoesNotFallBackToGuest() {
        var guest = guestSessions.issue();
        long id = open(null, guest.token());
        var write = append(id, null, guest.token(), UUID.randomUUID().toString(), QUESTION);
        assertThat(facts.read(member, guest.token(), write, approve(write), CALL)).isEmpty();
        verifyNoInteractions(catalog);
        when(catalog.read(PRODUCT_QUERY)).thenAnswer(ignored -> {
            guestSessions.revoke(guest.id());
            return product("stable");
        });
        assertThat(facts.read(null, guest.token(), write, approve(write), CALL)).isEmpty();
        verify(catalog).read(PRODUCT_QUERY);
    }

    @Test
    void currentProposalCanBeVerifiedWithoutChangingHistoryOrTheExistingCustomerRetry() {
        long id = open(member, null);
        String key = UUID.randomUUID().toString();
        var write = append(id, member, null, key, QUESTION);
        var proposal = prepare(write);
        var customerHistory = web.messages(id, member, null, 0L, 10);
        var staffHistory = admin.messages(id, 0L, 10);

        assertThat(facts.assessReadiness(member, null, proposal)).isEqualTo(Readiness.READY);
        var replay = append(id, member, null, key, QUESTION);
        assertThat(replay.inserted()).isFalse();
        assertThat(replay.message()).isEqualTo(write.message());
        assertThat(replay.conversationVersion()).isEqualTo(write.conversationVersion());
        assertThat(facts.prepareProposal(member, null, replay, approve(replay), CALL)).isEmpty();
        var replayAtWriteBoundary = new TransactionTemplate(transactions).execute(tx -> turns.lockCurrent(replay, member, null));
        assertThat(replayAtWriteBoundary).isNull();
        assertThat(web.messages(id, member, null, 0L, 10)).isEqualTo(customerHistory);
        assertThat(admin.messages(id, 0L, 10)).isEqualTo(staffHistory);
        assertThat(storedMessages.findAll()).filteredOn(message -> message.getConversationId() == id)
            .extracting(message -> message.getId()).containsExactly(write.message().id());
        verify(catalog).read(PRODUCT_QUERY);
        verifyNoInteractions(publisher);
    }

    @Test
    void proposalVerificationRequiresTheOriginalOwnerAndRejectsRevokedGuestCredentials() {
        var guest = guestSessions.issue();
        long id = open(null, guest.token());
        var write = append(id, null, guest.token(), UUID.randomUUID().toString(), QUESTION);
        when(catalog.read(PRODUCT_QUERY)).thenReturn(product("stable"));
        var proposal = facts.prepareProposal(null, guest.token(), write, approve(write), CALL).orElseThrow();

        assertThat(facts.validateProposal(null, guest.token(), proposal)).isTrue();
        clearInvocations(catalog);
        assertThat(facts.validateProposal(member, guest.token(), proposal)).isFalse();
        guestSessions.revoke(guest.id());
        assertThat(facts.validateProposal(null, guest.token(), proposal)).isFalse();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(tx -> facts.lockProposalTurn(null, guest.token(), proposal)))
            .isInstanceOf(GuestSessionException.class);
        verifyNoInteractions(catalog, publisher);
    }

    @Test
    void anotherAuthenticatedMemberCannotValidateOrLockTheOwnersProposal() {
        long id = open(member, null);
        var proposal = prepare(append(id, member, null, UUID.randomUUID().toString(), QUESTION));
        long otherMember = NEXT_MEMBER.getAndIncrement();
        assertThat(open(otherMember, null)).isNotEqualTo(id);

        assertThat(facts.assessReadiness(otherMember, null, proposal)).isEqualTo(Readiness.INELIGIBLE);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(tx -> facts.lockProposalTurn(otherMember, null, proposal)))
            .isInstanceOfSatisfying(ConversationException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(ConversationErrorCode.NOT_FOUND));
        verifyNoInteractions(catalog, publisher);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void guestRevocationDuringFinalEvidenceReadTakesPrecedenceOverEvidenceState(boolean remainsPublic) {
        var guest = guestSessions.issue();
        long id = open(null, guest.token());
        var write = append(id, null, guest.token(), UUID.randomUUID().toString(), QUESTION);
        var stableFacts = product("stable");
        when(catalog.read(PRODUCT_QUERY)).thenReturn(stableFacts);
        var proposal = facts.prepareProposal(null, guest.token(), write, approve(write), CALL).orElseThrow();
        clearInvocations(catalog);
        when(catalog.read(PRODUCT_QUERY)).thenAnswer(ignored -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            guestSessions.revoke(guest.id());
            return remainsPublic ? stableFacts : Missing.NOT_PUBLIC_OR_MISSING;
        });

        assertThat(facts.assessReadiness(null, guest.token(), proposal)).isEqualTo(Readiness.INELIGIBLE);
        assertThatThrownBy(() -> web.get(id, null, guest.token())).isInstanceOf(GuestSessionException.class);
        verify(catalog).read(PRODUCT_QUERY);
        assertThat(storedMessages.findAll()).filteredOn(message -> message.getConversationId() == id)
            .extracting(message -> message.getId()).containsExactly(write.message().id());
        verifyNoInteractions(publisher);
    }

    @Test
    void newCustomerTurnDuringFinalEvidenceReadDisqualifiesThePreviousMemberProposal() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        var proposal = prepare(write);
        when(catalog.read(PRODUCT_QUERY)).thenAnswer(ignored -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var next = append(id, member, null, UUID.randomUUID().toString(), "Another question");
            assertThat(next.inserted()).isTrue();
            assertThat(next.message().seq()).isEqualTo(write.message().seq() + 1);
            return product("stable");
        });

        assertThat(facts.assessReadiness(member, null, proposal)).isEqualTo(Readiness.INELIGIBLE);
        verify(catalog).read(PRODUCT_QUERY);
        assertThat(web.get(id, member, null).status()).isEqualTo("AI_ACTIVE");
        var history = web.messages(id, member, null, 0L, 10);
        assertThat(history.lastSeq()).isEqualTo(write.message().seq() + 1);
        assertThat(storedMessages.findAll()).filteredOn(message -> message.getConversationId() == id)
            .extracting(message -> message.getContent()).containsExactlyInAnyOrder(QUESTION, "Another question");
        verifyNoInteractions(publisher);
    }

    @Test
    void removedSizeChartNeedsReviewWithoutUsingProductDetailAsFallback() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        var chartQuery = new Query(PRODUCT, Language.EN, Resource.SIZE_CHART);
        var chartCall = new AiToolCall(CALL.id(), "read_public_size_chart", CALL.argumentsJson());
        var chart = new SizeChart("public-size-chart:" + PRODUCT, Unit.CM, List.of(new Column("1", "Shoulder")),
            List.of(new Row("M", List.of(new Cell("1", new BigDecimal("42"))))));
        when(catalog.read(chartQuery)).thenReturn(chart, chart, Missing.NO_SIZE_CHART);
        var proposal = facts.prepareProposal(member, null, write, approve(write), chartCall).orElseThrow();

        assertThat(facts.assessReadiness(member, null, proposal)).isEqualTo(Readiness.NEEDS_HANDOFF_REVIEW);
        assertThat(web.get(id, member, null).status()).isEqualTo("AI_ACTIVE");
        verify(catalog, times(3)).read(chartQuery);
        verifyNoMoreInteractions(catalog);
        assertThat(storedMessages.findAll()).filteredOn(message -> message.getConversationId() == id)
            .extracting(message -> message.getId()).containsExactly(write.message().id());
        verifyNoInteractions(publisher);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void newMessageOrVersionOnlyHandoffChangeMakesTheProposalStaleBeforeLookup(boolean newMessage) {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        var proposal = prepare(write);
        if (newMessage) {
            append(id, member, null, UUID.randomUUID().toString(), "Another question");
        } else {
            web.requestHandoff(id, member, null);
            assertThat(web.cancelHandoff(id, member, null).status()).isEqualTo("AI_ACTIVE");
        }

        assertThat(facts.validateProposal(member, null, proposal)).isFalse();
        verifyNoInteractions(catalog);
    }

    @Test
    void distinguishesChangedOrMissingFactsFromUnverifiableFactsWithoutWriting() {
        long id = open(member, null);
        var proposal = prepare(append(id, member, null, UUID.randomUUID().toString(), QUESTION));
        var existingConversation = admin.get(id);
        var existingHistory = admin.messages(id, 0L, 10);
        when(catalog.read(PRODUCT_QUERY)).thenReturn(product("changed"), Missing.NOT_PUBLIC_OR_MISSING, Missing.UNAVAILABLE);

        assertThat(facts.assessReadiness(member, null, proposal)).isEqualTo(Readiness.NEEDS_HANDOFF_REVIEW);
        assertThat(facts.assessReadiness(member, null, proposal)).isEqualTo(Readiness.NEEDS_HANDOFF_REVIEW);
        assertThat(facts.assessReadiness(member, null, proposal)).isEqualTo(Readiness.INELIGIBLE);
        assertThat(admin.get(id)).isEqualTo(existingConversation);
        assertThat(admin.messages(id, 0L, 10)).isEqualTo(existingHistory);
        verify(catalog, times(3)).read(PRODUCT_QUERY);
        verifyNoInteractions(publisher);
    }

    @Test
    void committedHandoffDuringEvidenceReadTakesPrecedenceOverConfirmedDisappearance() {
        long id = open(member, null);
        var proposal = prepare(append(id, member, null, UUID.randomUUID().toString(), QUESTION));
        var existingHistory = admin.messages(id, 0L, 10);
        var existingEvents = admin.get(id).events().size();
        when(catalog.read(PRODUCT_QUERY)).thenAnswer(ignored -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(web.requestHandoff(id, member, null).status()).isEqualTo("WAITING_AGENT");
            clearInvocations(publisher);
            return Missing.NOT_PUBLIC_OR_MISSING;
        });

        assertThat(facts.assessReadiness(member, null, proposal)).isEqualTo(Readiness.INELIGIBLE);
        assertThat(facts.assessReadiness(member, null, proposal)).isEqualTo(Readiness.INELIGIBLE);
        var detail = admin.get(id);
        assertThat(detail.conversation().status().code()).isEqualTo("WAITING_AGENT");
        assertThat(detail.events()).hasSize(existingEvents + 1);
        assertThat(admin.messages(id, 0L, 10)).isEqualTo(existingHistory);
        verify(catalog).read(PRODUCT_QUERY);
        verifyNoInteractions(publisher);
    }

    @Test
    void anExistingAiWriteDuringConfirmationWinsWithoutChangingItsReplay() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        var proposal = prepare(write);
        when(catalog.read(PRODUCT_QUERY)).thenAnswer(ignored -> {
            aiMessages.appendAiForMember(id, member, write.message().id(), "Synthetic existing answer");
            return product("stable");
        });

        assertThat(facts.assessReadiness(member, null, proposal)).isEqualTo(Readiness.INELIGIBLE);
        var replay = aiMessages.appendAiForMember(id, member, write.message().id(), "Synthetic existing answer");
        assertThat(storedMessages.findAll()).filteredOn(message -> message.getConversationId() == id)
            .extracting(message -> message.getId()).containsExactlyInAnyOrder(write.message().id(), replay.id());
        verify(catalog).read(PRODUCT_QUERY);
        verifyNoInteractions(publisher);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void finalCheckDeclinesWhileAgentAcceptanceHoldsTheDatabaseLockAndAfterItCommits(boolean remainsPublic) throws Exception {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        var proposal = prepare(write);
        var reading = new CountDownLatch(1);
        var releaseSource = new CountDownLatch(1);
        when(catalog.read(PRODUCT_QUERY)).thenAnswer(ignored -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            reading.countDown();
            assertThat(releaseSource.await(10, SECONDS)).isTrue();
            return remainsPublic ? product("stable") : Missing.NOT_PUBLIC_OR_MISSING;
        });

        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            var validation = worker.submit(() -> facts.assessReadiness(member, null, proposal));
            try {
                assertThat(reading.await(10, SECONDS)).isTrue();
                new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                    web.requestHandoff(id, member, null);
                    assertThat(admin.assign(id, ADMIN).conversation().status().code()).isEqualTo("HUMAN_ACTIVE");
                    releaseSource.countDown();
                    // 트랜잭션을 커밋하기 전에 결과가 나와야 NOWAIT 경합을 검증한다.
                    assertThat(validation).succeedsWithin(5, SECONDS).isEqualTo(Readiness.INELIGIBLE);
                });
            } finally {
                releaseSource.countDown();
            }
        }

        assertThat(admin.get(id).conversation().status().code()).isEqualTo("HUMAN_ACTIVE");
        assertThat(facts.assessReadiness(member, null, proposal)).isEqualTo(Readiness.INELIGIBLE);
        verify(catalog).read(PRODUCT_QUERY);
        assertThat(storedMessages.findAll()).filteredOn(message -> message.getConversationId() == id)
            .extracting(message -> message.getId()).containsExactly(write.message().id());
    }

    @Test
    void localCheckRequiresTheCallerTransactionAndExternalValidationRejectsIt() {
        long id = open(member, null);
        var write = append(id, member, null, UUID.randomUUID().toString(), QUESTION);
        var proposal = prepare(write);
        var transaction = new TransactionTemplate(transactions);

        assertThatThrownBy(() -> facts.lockProposalTurn(member, null, proposal)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> transaction.execute(tx -> facts.validateProposal(member, null, proposal)))
            .isInstanceOf(IllegalTransactionStateException.class);
        verifyNoInteractions(catalog, publisher);
    }

    @Test
    void finalLocalCheckRetainsTheConversationLockThroughItsCallerTransaction() {
        long id = open(member, null);
        var proposal = prepare(append(id, member, null, UUID.randomUUID().toString(), QUESTION));
        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                assertThat(facts.lockProposalTurn(member, null, proposal)).isNotNull();
                var competing = worker.submit(() -> {
                    try {
                        web.requestHandoff(id, member, null);
                        return null;
                    } catch (ConversationException failure) {
                        return failure.getErrorCode();
                    }
                });
                assertThat(competing).succeedsWithin(5, SECONDS).isEqualTo(ConversationErrorCode.LOCK_UNAVAILABLE);
            });
        }
        assertThat(web.requestHandoff(id, member, null).status()).isEqualTo("WAITING_AGENT");
    }

    private Proposal prepare(MessageAppendInfo write) {
        when(catalog.read(PRODUCT_QUERY)).thenAnswer(ignored -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return product("stable");
        });
        var proposal = facts.prepareProposal(member, null, write, approve(write), CALL).orElseThrow();
        verify(catalog, times(2)).read(PRODUCT_QUERY);
        clearInvocations(catalog);
        return proposal;
    }

    private long open(Long memberId, String token) {
        return Long.parseLong(web.open(memberId, token, new ConversationOpenCommand(ConversationLocale.EN)).id());
    }

    private MessageAppendInfo append(long id, Long memberId, String token, String key, String content) {
        return new TransactionTemplate(transactions).execute(tx -> memberId != null
            ? messages.appendTrackedForMember(id, memberId, key, content)
            : messages.appendTrackedForGuest(id, guests.resolveForUpdate(token), key, content));
    }

    private static ApprovedProduct approve(MessageAppendInfo write) {
        return new ApprovedProduct(write.message().conversationId(), write.message().id(), PRODUCT);
    }

    private static Product product(String name) {
        return new Product(SOURCE_ID, name, SaleStatus.ON_SALE, List.of(), List.of());
    }
}
