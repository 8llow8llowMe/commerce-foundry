package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiClient.SingleDispatchOptions;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiException.Reason;
import com.commercefoundry.ai.client.AiOutputValidator;
import com.commercefoundry.ai.client.AiRequest;
import com.commercefoundry.ai.client.AiStructuredResult;
import com.commercefoundry.ai.client.AiUsage;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.ai.ReorderExplanationAiAdapter.Explanation;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Uncertainty;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort.BudgetExceeded;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort.NotSent;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.json.JsonMapper;

class ReorderExplanationAiAdapterTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Facts FACTS = new Facts(30, 14, 12, 5, 3, 2, 4, null, List.of(Uncertainty.SHORT_HISTORY));
    private final AiClient aiClient = mock(AiClient.class);
    private final ReorderExplanationAiAdapter adapter = new ReorderExplanationAiAdapter(aiClient);

    @Test
    void sendsOnlyAllowlistedFactsWithVersionedPromptAndFixedLimits() {
        when(aiClient.completeSingleDispatch(any(), eq(Explanation.class), any(), any())).thenAnswer(call -> {
            AiRequest request = call.getArgument(0);
            assertThat(request.feature()).isEqualTo("reorder-explanation");
            assertThat(request.promptVersion()).isEqualTo(1);
            assertThat(request.callerRef()).isNull();
            assertThat(request.images()).isEmpty();
            assertThat(request.sensitiveValues()).isEmpty();
            assertThat(request.system()).contains("추천 수량과 금액을 계산하거나 제시하지 마세요");
            assertThat(JSON.readTree(request.prompt())).isEqualTo(JSON.readTree("""
                {"salesWindowDays":30,"effectiveDays":14,"netSoldQuantity":12,"recentSoldQuantity":5,
                 "previousSoldQuantity":3,"availableQuantity":2,"leadTimeDays":4,"incomingQuantity":null,
                 "uncertainties":["SHORT_HISTORY"]}
                """));
            assertThat((SingleDispatchOptions) call.getArgument(3))
                .isEqualTo(new SingleDispatchOptions(Duration.ofSeconds(20), Duration.ofSeconds(5), 160));

            AiOutputValidator<Explanation> validator = call.getArgument(2);
            assertThat(validator.validate(new Explanation(null))).isNotEmpty();
            assertThat(validator.validate(new Explanation("   "))).isNotEmpty();
            assertThat(validator.validate(new Explanation("가".repeat(301)))).isNotEmpty();
            Explanation output = new Explanation("최근 판매가 이전보다 늘었습니다.");
            assertThat(validator.validate(output)).isEmpty();
            return new AiStructuredResult<>(output, "stub-model", new AiUsage(1, 2, 0, 0), "completed", "stub-id");
        });

        assertThat(JSON.readTree(adapter.generate(FACTS))).isEqualTo(JSON.readTree("""
            {"explanation":"최근 판매가 이전보다 늘었습니다."}
            """));
        verify(aiClient).completeSingleDispatch(any(), eq(Explanation.class), any(), any());
        verifyNoMoreInteractions(aiClient);
    }

    @ParameterizedTest
    @EnumSource(value = Reason.class, names = {"BUSY", "METERING_FAILED"})
    void onlyPreDispatchFailuresPermitAnOuterRetry(Reason reason) {
        when(aiClient.completeSingleDispatch(any(), eq(Explanation.class), any(), any()))
            .thenThrow(new AiException(reason, "reorder-explanation"));

        assertThatThrownBy(() -> adapter.generate(FACTS)).isExactlyInstanceOf(NotSent.class).hasNoCause();
        verify(aiClient).completeSingleDispatch(any(), eq(Explanation.class), any(), any());
    }

    @Test
    void signalsBudgetExhaustionWithoutProviderDetails() {
        when(aiClient.completeSingleDispatch(any(), eq(Explanation.class), any(), any()))
            .thenThrow(new AiException(Reason.BUDGET_EXCEEDED, "reorder-explanation", null, "SENTINEL"));

        assertThatThrownBy(() -> adapter.generate(FACTS))
            .isExactlyInstanceOf(BudgetExceeded.class)
            .hasMessage(null)
            .hasNoCause();
        verify(aiClient).completeSingleDispatch(any(), eq(Explanation.class), any(), any());
        verifyNoMoreInteractions(aiClient);
    }

    @ParameterizedTest
    @EnumSource(value = Reason.class, names = {"BUSY", "METERING_FAILED", "BUDGET_EXCEEDED"}, mode = EnumSource.Mode.EXCLUDE)
    void allOtherFailuresAreTerminalAndDoNotExposeVendorDetails(Reason reason) {
        when(aiClient.completeSingleDispatch(any(), eq(Explanation.class), any(), any()))
            .thenThrow(new AiException(reason, "reorder-explanation", 503, "SENTINEL"));

        assertThatThrownBy(() -> adapter.generate(FACTS))
            .isExactlyInstanceOf(IllegalStateException.class)
            .hasMessageNotContaining("SENTINEL")
            .hasNoCause();
        verify(aiClient).completeSingleDispatch(any(), eq(Explanation.class), any(), any());
    }
}
