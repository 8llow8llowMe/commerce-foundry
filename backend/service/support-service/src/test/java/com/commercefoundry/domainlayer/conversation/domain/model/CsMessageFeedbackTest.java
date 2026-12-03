package com.commercefoundry.domainlayer.conversation.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback.Reason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CsMessageFeedbackTest {

    @ParameterizedTest
    @EnumSource(Reason.class)
    void supportsOnlyKnownReasonsWithAnOptionalMemo(Reason reason) {
        assertThat(new CsMessageFeedback(1, 2, 3, 4, reason, null).maskedMemo()).isNull();
        var feedback = new CsMessageFeedback(1, 2, 3, 4, reason, "x".repeat(500));
        assertThat(feedback.maskedMemo()).hasSize(500);
        assertThat(feedback.toString()).doesNotContain(feedback.maskedMemo());
    }

    @Test
    void rejectsInvalidKeysAndUnstorableMemo() {
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(0, 2, 3, 4, Reason.NO_EVIDENCE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 0, 3, 4, Reason.NO_EVIDENCE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 2, 0, 4, Reason.NO_EVIDENCE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 2, 3, 0, Reason.NO_EVIDENCE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 2, 3, 4, Reason.NO_EVIDENCE, " "));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 2, 3, 4, Reason.NO_EVIDENCE, "x".repeat(501)));
        assertThatIllegalArgumentException().isThrownBy(() -> new CsMessageFeedback(1, 2, 3, 4, Reason.NO_EVIDENCE, "\u0000x"));
    }
}
