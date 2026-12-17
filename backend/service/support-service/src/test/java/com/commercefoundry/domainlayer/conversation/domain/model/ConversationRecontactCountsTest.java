package com.commercefoundry.domainlayer.conversation.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ConversationRecontactCountsTest {

    @Test
    void leavesTheRateUncalculatedWhenThereAreNoEligibleTerminals() {
        assertThat(new ConversationRecontactCounts(0, 0, 0).recontactRate()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "3, 2",
        "5, 0",
        "4, 2",
        "9223372036854775807, 9223372036854775806"
    })
    void preservesTheExactNumeratorAndDenominator(long eligibleTerminalCount, long recontactedCount) {
        var counts = new ConversationRecontactCounts(eligibleTerminalCount, recontactedCount, 0);

        assertThat(counts.recontactRate()).contains(new ConversationRecontactRate(recontactedCount, eligibleTerminalCount));
    }

    @ParameterizedTest
    @CsvSource({"0, 1", "1, 2", "1, -1", "-1, 0"})
    void rejectsCountsThatCannotRepresentARecontactRate(long eligibleTerminalCount, long recontactedCount) {
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationRecontactCounts(eligibleTerminalCount, recontactedCount, 0).recontactRate());
    }

    @Test
    void keepsExcludedGuestTerminalsOutsideTheRateAndRejectsANegativeCount() {
        assertThat(new ConversationRecontactCounts(0, 0, 3).recontactRate()).isEmpty();
        assertThat(new ConversationRecontactCounts(2, 1, 5).recontactRate()).contains(new ConversationRecontactRate(1, 2));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConversationRecontactCounts(1, 0, -1));
    }

    @ParameterizedTest
    @CsvSource({
        "2, 3, 0.6667",
        "1, 3, 0.3333",
        "1, 8, 0.1250",
        "1, 20000, 0.0001",
        "1, 20001, 0.0000",
        "0, 5, 0.0000",
        "5, 5, 1.0000",
        "9223372036854775806, 9223372036854775807, 1.0000"
    })
    void roundsThePublicRateToFourDecimalsHalfUp(long numerator, long denominator, String expected) {
        assertThat(new ConversationRecontactRate(numerator, denominator).toDecimal()).isEqualTo(new BigDecimal(expected));
    }
}
