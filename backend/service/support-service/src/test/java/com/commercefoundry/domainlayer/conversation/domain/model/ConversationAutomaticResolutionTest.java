package com.commercefoundry.domainlayer.conversation.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolution.Status;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ConversationAutomaticResolutionTest {

    @Test
    void ratesOnlyObservedTerminalsAndKeepsAComputedZero() {
        var none = ConversationAutomaticResolution.observed(7, new ConversationAutomaticResolutionCounts(0, 0));
        assertThat(none.status()).isEqualTo(Status.NO_ELIGIBLE_TERMINALS);
        assertThat(none.rate()).isNull();
        var zero = ConversationAutomaticResolution.observed(7, new ConversationAutomaticResolutionCounts(3, 0));
        assertThat(zero.status()).isEqualTo(Status.OBSERVED);
        assertThat(zero.rate()).isEqualTo(new BigDecimal("0.0000"));
        assertThat(new ConversationAutomaticResolutionCounts(3, 2).rate()).isEqualTo(new BigDecimal("0.6667"));
        assertThat(new ConversationAutomaticResolutionCounts(20_000, 1).rate()).isEqualTo(new BigDecimal("0.0001"));
        assertThat(ConversationAutomaticResolution.disabled().rate()).isNull();
        assertThat(ConversationAutomaticResolution.beforeEvidence(7).rate()).isNull();
        assertThat(ConversationAutomaticResolution.observing(7).rate()).isNull();
    }

    @Test
    void rejectsCountsAndStatusesThatDoNotMatch() {
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationAutomaticResolutionCounts(1, 2));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationAutomaticResolutionCounts(1, -1));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationAutomaticResolution(Status.DISABLED, 7, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationAutomaticResolution(Status.BEFORE_EVIDENCE, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationAutomaticResolution(Status.OBSERVED, 7, null));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new ConversationAutomaticResolution(Status.OBSERVED, 7, new ConversationAutomaticResolutionCounts(0, 0)));
    }
}
