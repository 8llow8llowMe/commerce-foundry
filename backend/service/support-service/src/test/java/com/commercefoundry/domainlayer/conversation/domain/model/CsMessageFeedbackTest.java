package com.commercefoundry.domainlayer.conversation.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.tuple;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CsMessageFeedbackTest {

    @ParameterizedTest
    @EnumSource(CsMessageFeedbackReason.class)
    void supportsOnlyKnownReasonsWithAnOptionalMemo(CsMessageFeedbackReason reason) {
        assertThat(new CsMessageFeedback(1, 2, 3, 4, reason, null).maskedMemo()).isNull();
        var feedback = new CsMessageFeedback(1, 2, 3, 4, reason, "x".repeat(500));
        assertThat(feedback.maskedMemo()).hasSize(500);
        assertThat(feedback.toString()).doesNotContain(feedback.maskedMemo());
    }

    @Test
    void reasonsDescribeThemselvesForAdminResponses() {
        assertThat(CsMessageFeedbackReason.values()).extracting(CsMessageFeedbackReason::name, CsMessageFeedbackReason::getDisplayName)
            .containsExactly(
                tuple("WRONG_ANSWER", "잘못된 답변"),
                tuple("NO_EVIDENCE", "근거 없음"),
                tuple("POLICY_VIOLATION", "정책 위반"));
        for (CsMessageFeedbackReason reason : CsMessageFeedbackReason.values()) {
            var metadata = reason.toMetadata();
            assertThat(metadata.code()).isEqualTo(reason.name());
            assertThat(metadata.name()).isEqualTo(reason.getDisplayName());
            assertThat(metadata.description()).isNotBlank().isNotEqualTo(reason.getDisplayName());
        }
    }

    @Test
    void rejectsInvalidKeysAndUnstorableMemo() {
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(0, 2, 3, 4, CsMessageFeedbackReason.NO_EVIDENCE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 0, 3, 4, CsMessageFeedbackReason.NO_EVIDENCE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 2, 0, 4, CsMessageFeedbackReason.NO_EVIDENCE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 2, 3, 0, CsMessageFeedbackReason.NO_EVIDENCE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 2, 3, 4, CsMessageFeedbackReason.NO_EVIDENCE, " "));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 2, 3, 4, CsMessageFeedbackReason.NO_EVIDENCE, "x".repeat(501)));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 2, 3, 4, CsMessageFeedbackReason.NO_EVIDENCE, "\u0000x"));
    }
}
