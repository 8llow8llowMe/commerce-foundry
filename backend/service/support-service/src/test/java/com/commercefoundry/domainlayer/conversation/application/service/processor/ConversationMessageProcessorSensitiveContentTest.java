package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.MessageRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 메시지 쓰기의 민감 정보 판정(#471). 새로 저장하는 고객 메시지의 원문만 판정하고, 같은 키 재생과 상담원 메시지는 판정하지 않는다(항상 false).
 * 모든 값은 합성 시험 값이다(공개 시험 카드번호).
 */
class ConversationMessageProcessorSensitiveContentTest {
    private static final long CONVERSATION_ID = 10L;
    private static final long MEMBER_ID = 7L;
    private static final long AGENT_ID = 9L;
    private static final String KEY = "12345678-1234-1234-1234-123456789abc";
    private static final String CARD = "결제 카드 4111-1111-1111-1111 입니다";

    private final ConversationRepositoryPort conversations = mock(ConversationRepositoryPort.class);
    private final MessageRepositoryPort messages = mock(MessageRepositoryPort.class);
    private final SnowflakeIdGenerator ids = mock(SnowflakeIdGenerator.class);
    private final MessageContentPolicy policy = new MessageContentPolicy();
    private final ConversationMessageProcessor processor = new ConversationMessageProcessor(conversations, messages, policy, ids);

    @BeforeEach
    void storesWhatItIsGiven() {
        when(ids.generateId()).thenReturn(100L);
        when(conversations.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(messages.insertAndFlush(any())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void newCustomerMessageCarriesTheRawSensitiveFlag() {
        when(conversations.findByIdAndMemberIdForUpdate(CONVERSATION_ID, MEMBER_ID)).thenReturn(Optional.of(conversation(ConversationStatus.AI_ACTIVE, 0)));
        when(messages.findByConversationIdAndClientMessageId(CONVERSATION_ID, KEY)).thenReturn(Optional.empty());

        try (MockedStatic<InquiryClassifier> classifier = mockStatic(InquiryClassifier.class, CALLS_REAL_METHODS)) {
            var write = processor.appendTrackedForMember(CONVERSATION_ID, MEMBER_ID, KEY, CARD);

            assertThat(write.inserted()).isTrue();
            assertThat(write.sensitiveContent()).isTrue();
            assertThat(write.message().content()).doesNotContain("4111");
            // 저장 본문만으로는 NORMAL 인 문의도 원문의 민감 정보로 확인 필요가 된다. 저장은 순번과 함께 한 번이다(#222)
            assertThat(InquiryClassifier.classify(write.message().content()).urgency()).isEqualTo(InquiryUrgency.NORMAL);
            var saved = ArgumentCaptor.forClass(Conversation.class);
            verify(conversations, times(1)).saveAndFlush(saved.capture());
            assertThat(saved.getValue().lastSeq()).isEqualTo(1);
            assertThat(saved.getValue().inquiryCategory()).isEqualTo(InquiryCategory.ORDER);
            assertThat(saved.getValue().inquiryUrgency()).isEqualTo(InquiryUrgency.ELEVATED);
            classifier.verify(() -> InquiryClassifier.containsSensitiveData(anyString()), times(1));
        }
    }

    /** 재생은 마스킹된 본문만 비교하므로 원문이 처음과 다를 수 있다 — 원문을 판정하지 않고 false 로 싣는다. 이관 · 자동 답변은 inserted 일 때만 연다. */
    @Test
    void replayWithTheSameKeyDoesNotCarryTheRawFlag() {
        when(conversations.findByIdAndMemberIdForUpdate(CONVERSATION_ID, MEMBER_ID))
            .thenReturn(Optional.of(conversation(ConversationStatus.WAITING_AGENT, 1)));
        when(messages.findByConversationIdAndClientMessageId(CONVERSATION_ID, KEY)).thenReturn(Optional.of(
            new Message(100L, CONVERSATION_ID, 1, MessageAuthorType.CUSTOMER, MEMBER_ID, null, MessageStatus.COMPLETED, KEY, policy.canonicalize(CARD))));

        try (MockedStatic<InquiryClassifier> classifier = mockStatic(InquiryClassifier.class, CALLS_REAL_METHODS)) {
            var write = processor.appendTrackedForMember(CONVERSATION_ID, MEMBER_ID, KEY, CARD);

            assertThat(write.inserted()).isFalse();
            assertThat(write.sensitiveContent()).isFalse();
            classifier.verify(() -> InquiryClassifier.containsSensitiveData(anyString()), never());
            verify(conversations, never()).saveAndFlush(any());
        }
    }

    /** 비밀번호류를 가리지 않던 때(#1783 전) 저장한 메시지도 같은 원문이면 재생한다. 본문을 고치거나 새로 쓰지 않는다. */
    @Test
    void replayAcceptsMessagesStoredBeforeCredentialMasking() {
        String raw = "비밀번호는 qwer1234 입니다";
        when(conversations.findByIdAndMemberIdForUpdate(CONVERSATION_ID, MEMBER_ID))
            .thenReturn(Optional.of(conversation(ConversationStatus.WAITING_AGENT, 1)));
        when(messages.findByConversationIdAndClientMessageId(CONVERSATION_ID, KEY)).thenReturn(Optional.of(
            new Message(100L, CONVERSATION_ID, 1, MessageAuthorType.CUSTOMER, MEMBER_ID, null, MessageStatus.COMPLETED, KEY, raw)));

        assertThat(processor.appendTrackedForMember(CONVERSATION_ID, MEMBER_ID, KEY, raw).inserted()).isFalse();
        verify(messages, never()).insertAndFlush(any());
    }

    @Test
    void customerAndAgentMessagesAreStoredWithoutTheCredential() {
        when(conversations.findByIdAndMemberIdForUpdate(CONVERSATION_ID, MEMBER_ID)).thenReturn(Optional.of(conversation(ConversationStatus.AI_ACTIVE, 0)));
        when(conversations.findByIdForUpdate(CONVERSATION_ID)).thenReturn(Optional.of(conversation(ConversationStatus.HUMAN_ACTIVE, 1)));
        when(messages.findByConversationIdAndClientMessageId(CONVERSATION_ID, KEY)).thenReturn(Optional.empty());

        var customer = processor.appendTrackedForMember(CONVERSATION_ID, MEMBER_ID, KEY, "인증번호 482913 입니다");
        assertThat(customer.sensitiveContent()).isTrue();
        assertThat(customer.message().content()).isEqualTo("인증번호 [SECRET] 입니다");
        assertThat(processor.appendForAgent(CONVERSATION_ID, AGENT_ID, KEY, "임시 비밀번호 abcd1234").content()).isEqualTo("임시 비밀번호 [SECRET]");
    }

    @Test
    void agentMessagesAreNotInspected() {
        when(conversations.findByIdForUpdate(CONVERSATION_ID)).thenReturn(Optional.of(conversation(ConversationStatus.HUMAN_ACTIVE, 1)));
        when(messages.findByConversationIdAndClientMessageId(CONVERSATION_ID, KEY)).thenReturn(Optional.empty());

        try (MockedStatic<InquiryClassifier> classifier = mockStatic(InquiryClassifier.class, CALLS_REAL_METHODS)) {
            var message = processor.appendForAgent(CONVERSATION_ID, AGENT_ID, KEY, CARD);

            assertThat(message.authorType()).isEqualTo(MessageAuthorType.AGENT);
            var saved = ArgumentCaptor.forClass(Conversation.class);
            verify(conversations).saveAndFlush(saved.capture());
            assertThat(saved.getValue().inquiryCategory()).isNull();
            assertThat(saved.getValue().inquiryUrgency()).isNull();
            classifier.verify(() -> InquiryClassifier.containsSensitiveData(anyString()), never());
        }
    }

    private static Conversation conversation(ConversationStatus status, long lastSeq) {
        boolean handedOff = status != ConversationStatus.AI_ACTIVE;
        return new Conversation(CONVERSATION_ID, MEMBER_ID, null, ConversationLocale.KO, ConversationChannel.WEB, status, lastSeq, 0L,
            status == ConversationStatus.HUMAN_ACTIVE ? AGENT_ID : null, handedOff ? HandoffReason.AI_DECISION : null,
            handedOff ? Instant.parse("2026-12-18T00:00:00Z") : null, null, null);
    }
}
