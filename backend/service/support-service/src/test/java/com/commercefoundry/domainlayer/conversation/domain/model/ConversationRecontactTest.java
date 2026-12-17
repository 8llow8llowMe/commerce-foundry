package com.commercefoundry.domainlayer.conversation.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact.Status;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ConversationRecontactTest {

    @Test
    void disabledAndObservingCarryNoCountsOrRate() {
        assertThat(ConversationRecontact.disabled()).isEqualTo(new ConversationRecontact(Status.DISABLED, null, null));
        assertThat(ConversationRecontact.disabled().rate()).isNull();
        assertThat(ConversationRecontact.observing(7)).isEqualTo(new ConversationRecontact(Status.OBSERVING, 7, null));
        assertThat(ConversationRecontact.observing(7).rate()).isNull();
    }

    @Test
    void aZeroDenominatorIsNotReportedAsAZeroRate() {
        var none = ConversationRecontact.observed(7, new ConversationRecontactCounts(0, 0, 0));

        assertThat(none.status()).isEqualTo(Status.NO_ELIGIBLE_TERMINALS);
        assertThat(none.rate()).isNull();
    }

    @Test
    void onlyExcludedGuestTerminalsAreNoEligibleTerminalsThatStillCarryTheExcludedCount() {
        var guestsOnly = ConversationRecontact.observed(7, new ConversationRecontactCounts(0, 0, 4));

        assertThat(guestsOnly.status()).isEqualTo(Status.NO_ELIGIBLE_TERMINALS);
        assertThat(guestsOnly.counts().excludedGuestTerminalCount()).isEqualTo(4);
        assertThat(guestsOnly.rate()).isNull();
    }

    @Test
    void aPositiveDenominatorIsObservedEvenWithoutRecontacts() {
        var zero = ConversationRecontact.observed(7, new ConversationRecontactCounts(4, 0, 0));
        var some = ConversationRecontact.observed(3, new ConversationRecontactCounts(3, 2, 0));

        assertThat(zero.status()).isEqualTo(Status.OBSERVED);
        assertThat(zero.rate()).isEqualTo(new BigDecimal("0.0000"));
        assertThat(some.observationDays()).isEqualTo(3);
        assertThat(some.rate()).isEqualTo(new BigDecimal("0.6667"));
    }

    @Test
    void rejectsInconsistentStates() {
        var counts = new ConversationRecontactCounts(1, 0, 0);
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationRecontact(Status.DISABLED, 7, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationRecontact(Status.OBSERVING, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationRecontact(Status.OBSERVING, 7, counts));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationRecontact(Status.OBSERVED, 7, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationRecontact(Status.OBSERVED, 7, new ConversationRecontactCounts(0, 0, 0)));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationRecontact(Status.NO_ELIGIBLE_TERMINALS, 7, counts));
        assertThatNullPointerException().isThrownBy(() -> new ConversationRecontact(null, 7, null));
    }
}
