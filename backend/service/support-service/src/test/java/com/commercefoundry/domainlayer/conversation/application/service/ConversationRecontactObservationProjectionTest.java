package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.conversation.application.service.ConversationRecontactObservationFacade.Counts;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactRate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ConversationRecontactObservationProjectionTest {

    @Test
    void leavesTheRateUncalculatedWhenThereAreNoEligibleTerminals() {
        assertThat(new Counts(0, 0).recontactRate()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "3, 2",
        "5, 0",
        "4, 2",
        "9223372036854775807, 9223372036854775806"
    })
    void preservesTheExactNumeratorAndDenominator(long eligibleTerminalCount, long recontactedCount) {
        var counts = new Counts(eligibleTerminalCount, recontactedCount);

        assertThat(counts.recontactRate()).contains(new ConversationRecontactRate(recontactedCount, eligibleTerminalCount));
    }

    @ParameterizedTest
    @CsvSource({"0, 1", "1, 2", "1, -1", "-1, 0"})
    void rejectsCountsThatCannotRepresentARecontactRate(long eligibleTerminalCount, long recontactedCount) {
        assertThatIllegalArgumentException().isThrownBy(() -> new Counts(eligibleTerminalCount, recontactedCount).recontactRate());
    }
}
