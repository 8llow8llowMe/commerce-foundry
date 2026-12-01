package com.commercefoundry.domainlayer.reorderexplanation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Uncertainty;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationInputProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReorderExplanationInputPreparationTest {

    private static final Instant CALCULATED_AT = Instant.parse("2026-11-29T00:00:00.123456Z");
    private static final ReorderExplanationInput.Key KEY = new ReorderExplanationInput.Key(31L, CALCULATED_AT, "v1");

    private final ReorderExplanationInputProcessor processor =
        new ReorderExplanationInputProcessor(mock(ReorderExplanationInputPort.class), Clock.fixed(CALCULATED_AT, ZoneOffset.UTC));

    @Test
    void capturesOnlyCanonicalSnapshotFactsAndMasksStructuredPii() throws Exception {
        var input = processor.capture(command("  공\u200B개 상품 buyer@example.invalid\n", List.of(
            Uncertainty.SHORT_HISTORY, Uncertainty.INCOMING_UNKNOWN, Uncertainty.SHORT_HISTORY)));

        String expected = """
            {"productName":"공개 상품 [EMAIL]","salesWindowDays":28,"effectiveDays":20,"netSoldQuantity":19,\
            "recentSoldQuantity":10,"previousSoldQuantity":8,"availableQuantity":4,"leadTimeDays":null,"incomingQuantity":null,\
            "uncertainties":["INCOMING_UNKNOWN","SHORT_HISTORY"]}""";

        assertThat(input.factsJson()).isEqualTo(expected);
        assertThat(input.inputHash()).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(expected.getBytes(StandardCharsets.UTF_8))));
        assertThat(processor.capture(command("공개 상품 buyer@example.invalid", List.of(Uncertainty.INCOMING_UNKNOWN, Uncertainty.SHORT_HISTORY)))
            .inputHash()).isEqualTo(input.inputHash());
    }

    @Test
    void rejectsInvalidKeyActorAndUnusableProductName() {
        assertThatThrownBy(() -> new ReorderExplanationInput.Key(0L, CALCULATED_AT, "v1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReorderExplanationInput.Key(31L, CALCULATED_AT.plusNanos(1), "v1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReorderExplanationInput.Key(31L, CALCULATED_AT, "v".repeat(65))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PrepareReorderExplanationInputCommand(KEY, 0L, command("상품", List.of()).facts()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.capture(command("\n\u200B", List.of()))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.capture(command("가".repeat(256), List.of()))).isInstanceOf(IllegalArgumentException.class);
    }

    private static PrepareReorderExplanationInputCommand command(String productName, List<Uncertainty> uncertainties) {
        return new PrepareReorderExplanationInputCommand(KEY, 101L, new Facts(productName, 28, 20, 19, 10, 8, 4, null, null, uncertainties));
    }
}
