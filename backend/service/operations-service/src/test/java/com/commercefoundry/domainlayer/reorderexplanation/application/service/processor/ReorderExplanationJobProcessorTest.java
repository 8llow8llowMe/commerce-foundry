package com.commercefoundry.domainlayer.reorderexplanation.application.service.processor;

import static com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort.State.CURRENT;
import static com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort.State.STALE;
import static com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort.State.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Uncertainty;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort.BudgetExceeded;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort.NotSent;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.ReorderExplanationExecutionFacade;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.ReorderExplanationExecutionFacade.Acquired;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

class ReorderExplanationJobProcessorTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-11-29T00:01:00.123456Z");
    private static final Key KEY = new Key(300, NOW.minusSeconds(60), "v1");
    private static final long JOB_ID = 50;
    private static final UUID TOKEN = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String RESPONSE = "{\"explanation\":\"최근 판매 흐름과 가용 재고를 함께 확인하세요.\"}";

    private final JobExecution execution = mock(JobExecution.class);
    private final ReorderExplanationExecutionFacade state = mock(ReorderExplanationExecutionFacade.class);
    private final ReorderExplanationSnapshotPort snapshots = mock(ReorderExplanationSnapshotPort.class);
    private final ReorderExplanationProviderPort provider = mock(ReorderExplanationProviderPort.class);
    private final ReorderExplanationJobProcessor handler = new ReorderExplanationJobProcessor(state, snapshots, provider, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void setup() {
        when(execution.jobId()).thenReturn(JOB_ID);
        when(snapshots.check(KEY)).thenReturn(CURRENT);
        when(state.reserve(KEY, JOB_ID)).thenReturn(new Acquired(TOKEN));
        freeze(JSON.writeValueAsString(new Facts("고객정보처럼 보이는 상품명 hidden@example.test", 28, 20, 4, 3, 1, 2, null, null, List.of(Uncertainty.SHORT_HISTORY))));
    }

    @Test
    void fakeProviderSeesOnlyFrozenNumbersAndCodesAndOutcomeIsPlainExplanation() {
        when(provider.generate(any())).thenAnswer(call -> {
            String request = JSON.writeValueAsString(call.getArgument(0));
            assertThat(request).contains("\"netSoldQuantity\":4", "\"availableQuantity\":2", "\"uncertainties\":[\"SHORT_HISTORY\"]");
            assertThat(request).doesNotContain("hidden", "productName", "skuId", "jobId", "memberId", "inputHash", "orderId", "option", "recommended", "price");
            return RESPONSE;
        });

        var outcome = handler.execute(execution);

        assertThat(handler.permission()).isEqualTo(AdminPermission.INVENTORY_READ);
        assertThat(AnnotatedElementUtils.hasAnnotation(ReorderExplanationJobProcessor.class, Component.class)).isFalse();
        assertThat(outcome.file()).isNull();
        var result = JSON.readTree(outcome.resultJson());
        assertThat(result.size()).isEqualTo(2);
        assertThat(result.path("explanation").stringValue()).endsWith(ReorderExplanationJobPayload.SEASON_LIMIT);
        assertThat(result.path("generatedAt").stringValue()).isEqualTo(NOW.toString());
        verify(state).complete(eq(KEY), eq(JOB_ID), eq(TOKEN), any());
        verify(snapshots, times(3)).check(KEY);
    }

    @Test
    void staleBeforeReservationDoesNotSendAndTransientPreflightAllowsRetry() {
        when(snapshots.check(KEY)).thenReturn(STALE, UNAVAILABLE);

        assertFailure("SNAPSHOT_STALE", false);
        assertFailure("SNAPSHOT_UNAVAILABLE", true);
        verify(state, times(0)).reserve(any(), anyLong());
        verifyNoInteractions(provider);
    }

    @Test
    void unavailableAfterReservationDoesNotSendOrScheduleAnotherAttempt() {
        when(snapshots.check(KEY)).thenReturn(CURRENT, UNAVAILABLE);

        assertFailure("SNAPSHOT_UNAVAILABLE_RESERVED", false);
        verify(state).reserve(KEY, JOB_ID);
        verifyNoInteractions(provider);
    }

    @Test
    void staleAfterProviderNeverReturnsCandidate() {
        when(snapshots.check(KEY)).thenReturn(CURRENT, CURRENT, STALE);
        when(provider.generate(any())).thenReturn(RESPONSE);

        assertFailure("SNAPSHOT_STALE", false);
        verify(provider).generate(any());
    }

    @Test
    void provedNotSentAllowsAtMostOneRetryAndChecksSnapshotBeforeRetry() {
        when(provider.generate(any())).thenThrow(new NotSent(), new NotSent());

        assertFailure("NOT_SENT", false);
        verify(provider, times(2)).generate(any());
        verify(snapshots, times(3)).check(KEY);
    }

    @Test
    void snapshotReplacementBeforeNotSentRetryBlocksSecondCall() {
        when(provider.generate(any())).thenThrow(new NotSent());
        when(snapshots.check(KEY)).thenReturn(CURRENT, CURRENT, STALE);

        assertFailure("SNAPSHOT_STALE", false);
        verify(provider).generate(any());
    }

    @Test
    void providerExceptionOfUncertainDeliveryIsTerminalWithFixedMessage() {
        when(provider.generate(any())).thenThrow(new IllegalStateException("응답 원문 및 보안 정보"));

        assertFailure("SEND_UNKNOWN", false);
        verify(provider).generate(any());
    }

    @Test
    void exhaustedBudgetStopsTheJobWithTheFixedNoticeAndDoesNotSendAgain() {
        when(provider.generate(any())).thenThrow(new BudgetExceeded());

        assertFailure("BUDGET_EXCEEDED", false);
        assertThat(handler.failureNotice("REORDER_EXPLANATION_BUDGET_EXCEEDED"))
            .isEqualTo("AI 사용량 한도에 도달해 재주문 설명을 만들지 못했습니다.");
        verify(provider).generate(any());
        verify(state, times(0)).complete(any(), anyLong(), any(), any());
    }

    @Test
    void strictInputRejectsUnknownFrozenFieldsEvenWithNewMatchingHash() {
        freeze("{\"orderId\":150,\"productName\":\"원본 데이터\"}");

        assertFailure("INPUT_INVALID", false);
        verifyNoInteractions(provider, snapshots);
    }

    @Test
    void strictInputRejectsSubMicroGenerationAndExtraPayloadKeys() {
        String canonical = execution.payloadJson();
        when(execution.payloadJson()).thenReturn(canonical.replace(KEY.calculatedAt().toString(), "2026-11-29T00:00:00.123456001Z"),
            canonical.substring(0, canonical.length() - 1) + ",\"memberId\":50}");

        assertFailure("INPUT_INVALID", false);
        assertFailure("INPUT_INVALID", false);
        verifyNoInteractions(state, provider, snapshots);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"explanation\":\"# 판매가 늘었습니다\"}", "{\"explanation\":\"- 재고 확인이 필요합니다\"}", "{\"explanation\":\"_판매 추세_\"}",
        "{\"explanation\":\"<b>품절</b>\"}", "{\"explanation\":\"[상세](https://example.test)\"}", "{\"explanation\":\"첫째\\n둘째\"}",
        "{\"explanation\":\"010-1234-5678\"}", "{\"explanation\":\"문의 customer@example.test\"}",
        "{\"explanation\":\"설명\",\"recommendedQuantity\":100}", "{\"explanation\":\"설명\",\"explanation\":\"중복\"}",
        "{\"explanation\":123}", "{\"explanation\":\"설명\"}{}"
    })
    void rejectsNonPlainAndNonExplanationProviderResponses(String response) {
        when(provider.generate(any())).thenReturn(response);

        assertFailure("RESULT_INVALID", false);
        verify(provider).generate(any());
        verify(state, times(0)).complete(any(), anyLong(), any(), any());
    }

    private void freeze(String json) {
        String hash = ReorderExplanationInputProcessor.sha256(json);
        when(execution.payloadJson()).thenReturn(JSON.writeValueAsString(Map.of(
            "skuId", KEY.skuId(), "calculatedAt", KEY.calculatedAt().toString(), "recipeVersion", KEY.recipeVersion(), "inputHash", hash)));
        when(state.readInput(execution, KEY)).thenReturn(new ReorderExplanationInput(KEY, 70, json, hash, NOW));
    }

    private void assertFailure(String code, boolean retryable) {
        assertThatThrownBy(() -> handler.execute(execution))
            .isInstanceOfSatisfying(JobExecutionException.class, failed -> {
                assertThat(failed.getErrorCode()).isEqualTo("REORDER_EXPLANATION_" + code);
                assertThat(failed.isRetryable()).isEqualTo(retryable);
                assertThat(failed.getCause()).isNull();
                assertThat(failed.getMessage()).doesNotContain("응답 원문", "보안 정보");
            });
    }
}
