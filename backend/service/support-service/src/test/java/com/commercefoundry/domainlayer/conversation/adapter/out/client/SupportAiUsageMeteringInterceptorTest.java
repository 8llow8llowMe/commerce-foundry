package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiUsage;
import com.commercefoundry.ai.metering.AiCallContext;
import com.commercefoundry.ai.metering.AiCallHandle;
import com.commercefoundry.ai.metering.AiCallOutcome;
import com.commercefoundry.ai.metering.AiCallOutcome.Status;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient.ReserveRequest;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient.SettleRequest;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageFeignConfiguration;
import feign.FeignException;
import feign.Logger;
import feign.Request;
import feign.Response;
import feign.Retryer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class SupportAiUsageMeteringInterceptorTest {

    private static final String FEATURE = "support-faq";
    private static final long CALL_ID = 4611686018427387904L;
    private static final String PRIVATE_MARKER = "private-upstream-body";
    private static final String BUDGET_BODY =
        "{\"dataHeader\":{\"success\":false,\"resultCode\":\"AI_USAGE_001\",\"resultMessage\":\"" + PRIVATE_MARKER + "\"}}";
    private static final AiCallContext CONTEXT = new AiCallContext(
        "local-call-id", FEATURE, 3, "conversation:42:25", "synthetic-model", 128, 2048, 0, true, 1, 0, false, "openai");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Mock
    private SupportAiUsageClient client;

    @Test
    void forwardsOnlyReservationMetadataAndUsesReturnedLedgerId() {
        SupportAiUsageMeteringInterceptor interceptor = interceptor();
        ReserveRequest expected = new ReserveRequest(FEATURE, 3, "conversation:42:25", "synthetic-model", 128, 2048, 0, true, "openai");
        when(client.reserve(expected)).thenReturn(success("{\"callId\":\"" + CALL_ID + "\"}"));
        when(client.settle(eq(CALL_ID), any())).thenReturn(success("{\"applied\":true}"));

        AiCallHandle handle = interceptor.before(CONTEXT);
        interceptor.after(handle, new AiCallOutcome(Status.COMPLETED, new AiUsage(11, 7, 4, 2), "synthetic-answer-model", null, null, "msg_12", 71));

        verify(client).reserve(expected);
        verify(client).settle(CALL_ID, new SettleRequest("COMPLETED", 11L, 7L, 4L, 2L, "synthetic-answer-model", null, null, "msg_12", 71));
        verifyNoMoreInteractions(client);
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"UNUSABLE", "FAILED", "TIMEOUT", "NOT_SENT"})
    void preservesSettlementStatusAndKnownAmountsWithoutReplayingAnInapplicableSettlement(Status status) {
        SupportAiUsageMeteringInterceptor interceptor = interceptor();
        when(client.reserve(any())).thenReturn(success("{\"callId\":\"" + CALL_ID + "\"}"));
        when(client.settle(eq(CALL_ID), any())).thenReturn(success("{\"applied\":false}"));

        boolean charged = status == Status.UNUSABLE;
        AiUsage usage = charged ? new AiUsage(11, 7, 4, 2) : null;
        AiException.Reason reason = charged ? AiException.Reason.INVALID_RESPONSE
            : status == Status.NOT_SENT ? AiException.Reason.BUSY : AiException.Reason.UNAVAILABLE;
        Integer statusCode = status == Status.FAILED ? 529 : null;
        long elapsed = status == Status.NOT_SENT ? 0 : 49;
        interceptor.after(interceptor.before(CONTEXT), new AiCallOutcome(status, usage, "synthetic-model", reason, statusCode, null, elapsed));

        verify(client).reserve(any());
        verify(client).settle(CALL_ID, new SettleRequest(status.name(), charged ? 11L : null, charged ? 7L : null,
            charged ? 4L : null, charged ? 2L : null, "synthetic-model", reason.name(), statusCode, null, elapsed));
        verifyNoMoreInteractions(client);
    }

    @ParameterizedTest
    @MethodSource("reservationErrors")
    void allowsOnlyTheKnownBudgetFailureAndHidesRemoteErrorContent(int status, String body, AiException.Reason expected) {
        when(client.reserve(any())).thenThrow(httpError(status, body));

        assertThatExceptionOfType(AiException.class).isThrownBy(() -> interceptor().before(CONTEXT))
            .withMessageNotContaining(PRIVATE_MARKER)
            .withNoCause()
            .satisfies(error -> assertThat(error.reason()).isEqualTo(expected));

        verify(client).reserve(any());
        verifyNoMoreInteractions(client);
    }

    private static Stream<Arguments> reservationErrors() {
        return Stream.of(
            Arguments.of(429, BUDGET_BODY, AiException.Reason.BUDGET_EXCEEDED),
            Arguments.of(403, BUDGET_BODY, AiException.Reason.METERING_FAILED),
            Arguments.of(409, BUDGET_BODY, AiException.Reason.METERING_FAILED),
            Arguments.of(503, BUDGET_BODY, AiException.Reason.METERING_FAILED),
            Arguments.of(429, BUDGET_BODY.replace("AI_USAGE_001", "AI_USAGE_002"), AiException.Reason.METERING_FAILED),
            Arguments.of(429, BUDGET_BODY.replace("false", "true"), AiException.Reason.METERING_FAILED),
            Arguments.of(429, PRIVATE_MARKER, AiException.Reason.METERING_FAILED),
            Arguments.of(429, BUDGET_BODY + " ".repeat(16 * 1024), AiException.Reason.METERING_FAILED));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"callId\":1}", "{\"callId\":\"0\"}", "{\"callId\":\"-2\"}", "{\"callId\":\"03\"}",
        "{\"callId\":\"+4\"}", "{\"callId\":\" 7\"}", "{\"callId\":\"9223372036854775808\"}"})
    void rejectsMissingOrNonCanonicalLedgerIds(String body) {
        when(client.reserve(any())).thenReturn(success(body));

        assertThatExceptionOfType(AiException.class).isThrownBy(() -> interceptor().before(CONTEXT))
            .withNoCause().satisfies(error -> assertThat(error.reason()).isEqualTo(AiException.Reason.METERING_FAILED));

        verify(client).reserve(any());
        verifyNoMoreInteractions(client);
    }

    @Test
    void refusesWithCircuitOpenAndNeverCallsLedger() {
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("operations-service").transitionToForcedOpenState();
        SupportAiUsageMeteringInterceptor interceptor = new SupportAiUsageMeteringInterceptor(client, JSON, registry);

        assertThatExceptionOfType(AiException.class).isThrownBy(() -> interceptor.before(CONTEXT))
            .withNoCause().satisfies(error -> assertThat(error.reason()).isEqualTo(AiException.Reason.METERING_FAILED));
        verifyNoInteractions(client);
    }

    @Test
    void neverRetriesUncertainSettlementAndHidesRemoteErrorContent() {
        SupportAiUsageMeteringInterceptor interceptor = interceptor();
        when(client.reserve(any())).thenReturn(success("{\"callId\":\"" + CALL_ID + "\"}"));
        when(client.settle(eq(CALL_ID), any())).thenThrow(httpError(503, PRIVATE_MARKER));
        AiCallHandle handle = interceptor.before(CONTEXT);
        AiCallOutcome outcome = new AiCallOutcome(Status.TIMEOUT, null, "synthetic-model", AiException.Reason.UNAVAILABLE, null, null, 41);

        assertThatExceptionOfType(AiException.class).isThrownBy(() -> interceptor.after(handle, outcome))
            .withMessageNotContaining(PRIVATE_MARKER).withNoCause()
            .satisfies(error -> assertThat(error.reason()).isEqualTo(AiException.Reason.METERING_FAILED));
        verify(client).reserve(any());
        verify(client).settle(eq(CALL_ID), any());
        verifyNoMoreInteractions(client);
    }

    @Test
    void registryFeignTransportHasDeadlinesAndDisablesRedirectsRetriesAndLogging() {
        SupportAiUsageFeignConfiguration transport = new SupportAiUsageFeignConfiguration();
        assertThat(transport.supportAiUsageOptions().connectTimeoutMillis()).isEqualTo(2_000);
        assertThat(transport.supportAiUsageOptions().readTimeoutMillis()).isEqualTo(3_000);
        assertThat(transport.supportAiUsageOptions().isFollowRedirects()).isFalse();
        assertThat(transport.supportAiUsageRetryer()).isSameAs(Retryer.NEVER_RETRY);
        assertThat(transport.supportAiUsageLoggerLevel()).isEqualTo(Logger.Level.NONE);
    }

    private SupportAiUsageMeteringInterceptor interceptor() {
        return new SupportAiUsageMeteringInterceptor(client, JSON, CircuitBreakerRegistry.ofDefaults());
    }

    private static JsonNode success(String body) {
        return JSON.readTree("{\"dataHeader\":{\"success\":true,\"resultCode\":null},\"dataBody\":" + body + "}");
    }

    private static FeignException httpError(int status, String body) {
        Request request = Request.create(Request.HttpMethod.POST, "http://operations-service/internal/v1/ai-usage/reservations",
            Map.of(), null, StandardCharsets.UTF_8, null);
        return FeignException.errorStatus("reserve", Response.builder().request(request).status(status)
            .reason(PRIVATE_MARKER).headers(Map.of()).body(body, StandardCharsets.UTF_8).build());
    }
}
