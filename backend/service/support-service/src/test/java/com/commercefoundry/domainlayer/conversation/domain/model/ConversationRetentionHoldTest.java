package com.commercefoundry.domainlayer.conversation.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold.Release;
import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 대화별 보존 보류(#470)의 전이와 시각 규칙. */
class ConversationRetentionHoldTest {

    private static final Instant PLACED_AT = Instant.parse("2026-12-30T03:00:00.123456Z");
    private static final ConversationRetentionHold PLACED =
        ConversationRetentionHold.place(1, 101, ConversationRetentionHoldReason.PAYMENT_DISPUTE, 99, PLACED_AT.plusNanos(789));

    @Test
    @DisplayName("걸면 해제 기록이 없고, 시각은 저장 칸과 같은 마이크로초다")
    void placing() {
        assertThat(PLACED).isEqualTo(new ConversationRetentionHold(1, 101, ConversationRetentionHoldReason.PAYMENT_DISPUTE, 99, PLACED_AT, null, null));
        assertThat(PLACED.active()).isTrue();
    }

    @Test
    @DisplayName("풀면 해제 기록만 더해지고, 한 번 푼 기록은 덮지 못한다")
    void releasing() {
        var stored = new ConversationRetentionHold(1, 101, ConversationRetentionHoldReason.PAYMENT_DISPUTE, 99, PLACED_AT, null, 0L);

        var released = stored.release(ConversationRetentionHoldReleaseReason.REASON_ENDED, 98, PLACED_AT.plusSeconds(60).plusNanos(999));

        assertThat(released.active()).isFalse();
        assertThat(released).isEqualTo(new ConversationRetentionHold(1, 101, ConversationRetentionHoldReason.PAYMENT_DISPUTE, 99, PLACED_AT,
            new Release(ConversationRetentionHoldReleaseReason.REASON_ENDED, 98, PLACED_AT.plusSeconds(60)), 0L));
        assertThatIllegalStateException()
            .isThrownBy(() -> released.release(ConversationRetentionHoldReleaseReason.PLACED_BY_MISTAKE, 97, PLACED_AT.plusSeconds(120)));
    }

    @ParameterizedTest
    @CsvSource({"-1000000, 0", "-1, 0", "0, 0", "1, 0", "1000, 1000"})
    @DisplayName("다른 인스턴스의 시계가 늦어 해제가 앞서면 건 시각으로 올린다")
    void releaseNeverPrecedesPlacing(long offsetNanos, long expectedNanos) {
        var released = PLACED.release(ConversationRetentionHoldReleaseReason.REASON_ENDED, 98, PLACED_AT.plusNanos(offsetNanos));

        assertThat(released.release().releasedAt()).isEqualTo(PLACED_AT.plusNanos(expectedNanos));
    }

    @Test
    @DisplayName("아이디는 양수이고, 저장된 해제 시각이 건 시각보다 앞설 수 없다")
    void rejectsInvalidState() {
        assertThatIllegalArgumentException().isThrownBy(() -> ConversationRetentionHold.place(0, 101, ConversationRetentionHoldReason.LEGAL_REQUEST, 99, PLACED_AT));
        assertThatIllegalArgumentException().isThrownBy(() -> ConversationRetentionHold.place(1, 0, ConversationRetentionHoldReason.LEGAL_REQUEST, 99, PLACED_AT));
        assertThatIllegalArgumentException().isThrownBy(() -> ConversationRetentionHold.place(1, 101, ConversationRetentionHoldReason.LEGAL_REQUEST, 0, PLACED_AT));
        assertThatIllegalArgumentException().isThrownBy(() -> PLACED.release(ConversationRetentionHoldReleaseReason.REASON_ENDED, 0, PLACED_AT));
        var early = new Release(ConversationRetentionHoldReleaseReason.REASON_ENDED, 98, PLACED_AT.minusNanos(1_000));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new ConversationRetentionHold(1, 101, ConversationRetentionHoldReason.LEGAL_REQUEST, 99, PLACED_AT, early, 1L));
    }

    @Test
    @DisplayName("사유는 모두 화면 이름과 설명이 있다")
    void reasonsHaveBusinessNames() {
        Stream.<CodeNameDescribable[]>of(ConversationRetentionHoldReason.values(), ConversationRetentionHoldReleaseReason.values()).flatMap(Stream::of)
            .map(CodeNameDescribable::toMetadata).forEach(metadata -> {
                assertThat(metadata.name()).isNotBlank().isNotEqualTo(metadata.code());
                assertThat(metadata.description()).isNotBlank().isNotEqualTo(metadata.name());
            });
    }
}
