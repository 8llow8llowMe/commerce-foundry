package com.commercefoundry.domainlayer.conversation.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;

class MessageTest {
    private static final String KEY = "12345678-1234-1234-1234-123456789abc";
    private static final String HASH = "ab".repeat(32);

    @Test
    void identifiersSequenceAndOriginalActorAreInvariant() {
        for (long[] values : new long[][] {{0, 2, 1}, {1, 0, 1}, {1, 2, 0}, {1, 2, -1}}) {
            assertThatThrownBy(() -> message(values[0], values[1], values[2], 3L, null)).isInstanceOf(IllegalArgumentException.class);
        }
        for (Long[] actor : new Long[][] {{null, null}, {1L, 2L}, {0L, null}, {null, -1L}}) {
            assertThatThrownBy(() -> message(1, 2, 1, actor[0], actor[1])).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(message(1, 2, 1, null, 3L).authorGuestSessionId()).isEqualTo(3);
        assertThat(message(1, 2, 1, 3L, null).toString()).doesNotContain(KEY, "body");
    }

    @Test
    void aiSourceAndHumanAuthorAndKeyAreMutuallyExclusive() {
        var ai = new Message(1, 2, 3, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, "synthetic answer", 987L);
        assertThat(ai.sourceCustomerMessageId()).isEqualTo(987L);
        assertThat(ai.toString()).doesNotContain("synthetic answer", "987");
        assertThatThrownBy(() -> new Message(1, 2, 3, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, "answer", null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Message(1, 2, 3, MessageAuthorType.AI, 4L, null, MessageStatus.COMPLETED, null, "answer", 987L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Message(1, 2, 3, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, KEY, "answer", 987L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Message(1, 2, 3, MessageAuthorType.CUSTOMER, 4L, null, MessageStatus.COMPLETED, KEY, "answer", 987L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Message(1, 2, 3, MessageAuthorType.AGENT, null, 4L, MessageStatus.COMPLETED, KEY, "answer"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sequenceOverflowCannotWrap() {
        var conversation = new Conversation(1, 2L, null, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.AI_ACTIVE, Long.MAX_VALUE, 1L);
        assertThatThrownBy(conversation::advanceSequence).isInstanceOf(ArithmeticException.class);
        assertThat(conversation.lastSeq()).isEqualTo(Long.MAX_VALUE);
    }

    private Message message(long id, long conversation, long seq, Long member, Long guest) {
        return new Message(id, conversation, seq, MessageAuthorType.CUSTOMER, member, guest, MessageStatus.COMPLETED, KEY, "body");
    }

    @Test
    void publicAiAnswerNeedsPublishedEvidenceOrAMemberShipmentAnswer() {
        Message grounded = new Message(1, 2, 3, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, "answer", 1L, 10L, 1);
        Message shipment = new Message(1, 2, 3, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, "answer", 1L, null, null, true);
        Message internal = new Message(1, 2, 3, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, "answer", 1L);
        Message customer = new Message(1, 2, 3, MessageAuthorType.CUSTOMER, 5L, null, MessageStatus.COMPLETED,
            "12345678-1234-1234-1234-123456789abc", "question");

        assertThat(grounded.isPublicAiAnswer(true)).isTrue();
        assertThat(grounded.isPublicAiAnswer(false)).isTrue();
        assertThat(shipment.isPublicAiAnswer(true)).isTrue();
        assertThat(shipment.isPublicAiAnswer(false)).isFalse();
        assertThat(internal.isPublicAiAnswer(true)).isFalse();
        assertThat(customer.isPublicAiAnswer(true)).isFalse();

        Message catalog = catalogAnswer(MessageAuthorType.AI, null, null, false, "public-product:9007199254740993", HASH);
        assertThat(catalog.isPublicAiAnswer(true)).isTrue();
        assertThat(catalog.isPublicAiAnswer(false)).isTrue();
        assertThat(catalog.toString()).doesNotContain("9007199254740993", HASH);
    }

    @Test
    void catalogEvidenceIsAPairOnAnAiAnswerWithoutAnotherGround() {
        assertThat(catalogAnswer(MessageAuthorType.AI, null, null, false, "public-size-chart:1", HASH).catalogSourceId()).isEqualTo("public-size-chart:1");
        assertThat(catalogAnswer(MessageAuthorType.AI, null, null, false, null, null).isPublicAiAnswer(true)).isFalse();

        for (String source : new String[] {null, "", "public-product:", "public-product:0", "public-product:-1", "product:1", "public-order:1",
            "public-product:12345678901234567890", " public-product:1"}) {
            assertThatThrownBy(() -> catalogAnswer(MessageAuthorType.AI, null, null, false, source, HASH)).isInstanceOf(IllegalArgumentException.class);
        }
        for (String hash : new String[] {null, "", "ab", HASH.toUpperCase(), HASH + "0"}) {
            assertThatThrownBy(() -> catalogAnswer(MessageAuthorType.AI, null, null, false, "public-product:1", hash))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> catalogAnswer(MessageAuthorType.AI, 10L, 1, false, "public-product:1", HASH)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalogAnswer(MessageAuthorType.AI, null, null, true, "public-product:1", HASH)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalogAnswer(MessageAuthorType.CUSTOMER, null, null, false, "public-product:1", HASH))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static Message catalogAnswer(MessageAuthorType author, Long documentId, Integer revision, boolean shipment, String source, String hash) {
        boolean ai = author == MessageAuthorType.AI;
        return new Message(1, 2, 3, author, ai ? null : 5L, null, MessageStatus.COMPLETED, ai ? null : KEY, "answer", ai ? 1L : null,
            documentId, revision, shipment, source, hash);
    }
}
