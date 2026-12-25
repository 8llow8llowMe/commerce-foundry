package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.PaymentApprovalOutcomeSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.PaymentApprovalOutcomeSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentApprovalOutcomeSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentApprovalOutcomeSourceException.Reason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes.CurrencyOutcome;
import com.commercefoundry.shared.commerce.CurrencyCode;
import feign.Feign;
import feign.FeignException;
import feign.Request;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * payment 결제 승인 결과 집계 원천 (#224) — 경로 · 질의 전달, 응답 계약 검증(모르는 통화 · 중복 · 순서 · 건수 · 0/null · 창 · 정밀도 위반은 원격 본문 없이 닫힘),
 * 상태 코드별 고정 사유, 서킷 열림 · 분리.
 */
@ExtendWith(OutputCaptureExtension.class)
class PaymentApprovalOutcomeSourceClientAdapterTest {

    private static final String PATH = "/internal/v1/payment-observations/approval-outcomes";
    private static final Instant FROM = Instant.parse("2026-12-17T02:00:00Z");
    private static final Instant CUTOFF = Instant.parse("2026-12-17T02:59:00Z");
    private static final Instant AT = Instant.parse("2026-12-17T02:30:03.123456Z");
    private static final String MARKER = "synthetic-remote-body";

    private final PaymentApprovalOutcomeSourceClient client = mock(PaymentApprovalOutcomeSourceClient.class);
    private final PaymentApprovalOutcomeSourceClientAdapter adapter = new PaymentApprovalOutcomeSourceClientAdapter(client,
        new PaymentApprovalOutcomeSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

    @Test
    void readsEachCurrencyInCodeOrderIncludingANullFailureTime() {
        reply(currencies(row("KRW", 0, 12, null), row("USD", 3, 0, AT)));

        assertThat(adapter.readOutcomes(FROM, CUTOFF).currencies()).containsExactly(new CurrencyOutcome(CurrencyCode.KRW, 0, 12, null),
            new CurrencyOutcome(CurrencyCode.USD, 3, 0, AT));
        verify(client).readOutcomes(FROM.toString(), CUTOFF.toString());
    }

    @Test
    void anEmptyResultTheEdgesOfTheWindowAndTheWholeLongRangeAreValid() {
        reply(currencies());
        assertThat(adapter.readOutcomes(FROM, CUTOFF).currencies()).isEmpty();

        reply(currencies(row("KRW", Long.MAX_VALUE, Long.MAX_VALUE, FROM), row("USD", 1, 0, CUTOFF.minusNanos(1_000))));
        assertThat(adapter.readOutcomes(FROM, CUTOFF).currencies()).extracting(CurrencyOutcome::failedOrderCount).containsExactly(Long.MAX_VALUE, 1L);
    }

    @Test
    void unknownFieldsAreIgnored() {
        reply(envelope("{\"currencies\":[{\"currency\":\"KRW\",\"failedOrderCount\":1,\"approvedOrderCount\":2,\"lastFailedAttemptAt\":\"" + AT
            + "\",\"note\":\"x\"}],\"extra\":1}"));

        assertThat(adapter.readOutcomes(FROM, CUTOFF).currencies()).containsExactly(new CurrencyOutcome(CurrencyCode.KRW, 1, 2, AT));
    }

    @Test
    void contractViolationsFailClosedWithoutTheRemoteBody(CapturedOutput output) {
        var ok = row("KRW", 3, 4, AT);
        var bodies = new ArrayList<String>(List.of(
            "", "null", "[]", "{\"dataHeader\":{\"success\":true}}", currencies(ok) + " {}",
            "{\"dataHeader\":{\"success\":false,\"resultCode\":\"PAYMENT_OBSERVATION_001\",\"resultMessage\":\"" + MARKER + "\",\"fieldErrors\":null},\"dataBody\":null}",
            envelope("{}"), envelope("{\"currencies\":null}"), envelope("{\"currencies\":{}}"), envelope("{\"currencies\":[null]}"),
            envelope("{\"currencies\":[],\"currencies\":[]}"),
            // 통화: 모름 · 소문자 · 빠짐 · 중복 · 내림차순 · 아는 통화 수보다 많음
            currencies(row(MARKER, 3, 4, AT)), currencies(row("krw", 3, 4, AT)),
            envelope("{\"currencies\":[{\"failedOrderCount\":3,\"approvedOrderCount\":4,\"lastFailedAttemptAt\":\"" + AT + "\"}]}"),
            currencies(ok, ok), currencies(row("USD", 3, 4, AT), ok), currencies(ok, row("USD", 3, 4, AT), row("USD", 3, 4, AT)),
            // 건수: 음수 · 둘 다 0 · 정수 아님 · 문자열 · long 범위 초과 · null · 빠짐
            currencies(row("KRW", "-1", "4", AT)), currencies(row("KRW", "3", "-1", AT)), currencies(row("KRW", 0, 0, null)),
            currencies(row("KRW", "3.0", "4", AT)), currencies(row("KRW", "3", "4.5", AT)), currencies(row("KRW", "\"3\"", "4", AT)),
            currencies(row("KRW", "9223372036854775808", "4", AT)), currencies(row("KRW", "3", "18446744073709551620", AT)), currencies(row("KRW", "null", "4", null)),
            envelope("{\"currencies\":[{\"currency\":\"KRW\",\"failedOrderCount\":3,\"lastFailedAttemptAt\":\"" + AT + "\"}]}"),
            // 마지막 실패 시각: 실패 0 인데 있음 · 실패가 있는데 null · 빠짐 · 창 밖 · 나노초 · 형식
            currencies(row("KRW", 0, 4, AT)), currencies(row("KRW", 3, 4, null)),
            envelope("{\"currencies\":[{\"currency\":\"KRW\",\"failedOrderCount\":0,\"approvedOrderCount\":4}]}"),
            currencies(row("KRW", 3, 4, FROM.minusNanos(1_000))), currencies(row("KRW", 3, 4, CUTOFF)), currencies(row("KRW", 3, 4, AT.plusNanos(1))),
            envelope("{\"currencies\":[{\"currency\":\"KRW\",\"failedOrderCount\":3,\"approvedOrderCount\":4,\"lastFailedAttemptAt\":\"" + MARKER + "\"}]}"),
            envelope("{\"currencies\":[{\"currency\":\"KRW\",\"failedOrderCount\":3,\"approvedOrderCount\":4,\"lastFailedAttemptAt\":1766000000}]}")));
        for (var body : bodies) {
            reply(body);
            assertInvalid(body);
        }
        when(client.readOutcomes(anyString(), anyString())).thenReturn(ResponseEntity.status(HttpStatus.NO_CONTENT).body(currencies()));
        assertInvalid("204");
        when(client.readOutcomes(anyString(), anyString())).thenReturn(null);
        assertInvalid("null response");
        assertThat(output.getAll()).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @CsvSource({"401, UNAUTHENTICATED", "403, FORBIDDEN", "400, REQUEST_REJECTED", "404, REQUEST_REJECTED", "408, UNAVAILABLE", "429, UNAVAILABLE",
        "500, UNAVAILABLE", "503, UNAVAILABLE"})
    void remoteStatusesMapToFixedReasonsWithoutTheRemoteBody(int status, Reason reason, CapturedOutput output) {
        when(client.readOutcomes(anyString(), anyString())).thenThrow(feignError(status));

        assertThatThrownBy(() -> adapter.readOutcomes(FROM, CUTOFF)).isInstanceOf(PaymentApprovalOutcomeSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER)
            .extracting(error -> ((PaymentApprovalOutcomeSourceException) error).reason()).isEqualTo(reason);
        assertThat(output.getAll()).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"transport", "decode"})
    void transportAndDecodeFailuresHideTheCause(String kind) {
        RuntimeException failure = "decode".equals(kind) ? new DecodeException(200, MARKER, request()) : new IllegalStateException(MARKER);
        when(client.readOutcomes(anyString(), anyString())).thenThrow(failure);

        assertThatThrownBy(() -> adapter.readOutcomes(FROM, CUTOFF)).isInstanceOf(PaymentApprovalOutcomeSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER)
            .extracting(error -> ((PaymentApprovalOutcomeSourceException) error).reason())
            .isEqualTo("decode".equals(kind) ? Reason.INVALID_RESPONSE : Reason.UNAVAILABLE);
    }

    @Test
    void anOpenCircuitFailsWithoutCallingPayment() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("payment-approval-outcomes").transitionToOpenState();
        var openAdapter = new PaymentApprovalOutcomeSourceClientAdapter(client, new PaymentApprovalOutcomeSourceInternalResponseSupport(registry));

        assertThatThrownBy(() -> openAdapter.readOutcomes(FROM, CUTOFF)).isInstanceOf(PaymentApprovalOutcomeSourceException.class).hasNoCause()
            .extracting(error -> ((PaymentApprovalOutcomeSourceException) error).reason()).isEqualTo(Reason.UNAVAILABLE);
        verify(client, never()).readOutcomes(anyString(), anyString());
    }

    @Test
    void theOtherPaymentSourceCircuitsAreSeparate() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("payment-service").transitionToOpenState();
        registry.circuitBreaker("payment-unknown-candidates").transitionToOpenState();
        var separate = new PaymentApprovalOutcomeSourceClientAdapter(client, new PaymentApprovalOutcomeSourceInternalResponseSupport(registry));
        reply(currencies());

        assertThat(separate.readOutcomes(FROM, CUTOFF).currencies()).isEmpty();
    }

    @Test
    void feignSendsOnlyTheWindowOnTheInternalPath() {
        var requests = new ArrayList<URI>();
        var feignClient = Feign.builder().contract(new SpringMvcContract())
            .client((request, options) -> {
                requests.add(URI.create(request.url()));
                return feign.Response.builder().status(200).request(request).build();
            })
            .decoder((response, type) -> ResponseEntity.ok(currencies()))
            .target(PaymentApprovalOutcomeSourceClient.class, "http://payment-service");
        var transportAdapter = new PaymentApprovalOutcomeSourceClientAdapter(feignClient,
            new PaymentApprovalOutcomeSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

        assertThat(transportAdapter.readOutcomes(FROM.plusNanos(1_000), CUTOFF).currencies()).isEmpty();

        assertThat(requests).singleElement().satisfies(uri -> {
            assertThat(uri.getPath()).isEqualTo(PATH);
            assertThat(queryOf(uri)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "fromInclusive", "2026-12-17T02:00:00.000001Z", "cutoffExclusive", "2026-12-17T02:59:00Z"));
        });
    }

    private void assertInvalid(String description) {
        assertThatThrownBy(() -> adapter.readOutcomes(FROM, CUTOFF), description).isInstanceOf(PaymentApprovalOutcomeSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER)
            .extracting(error -> ((PaymentApprovalOutcomeSourceException) error).reason()).isEqualTo(Reason.INVALID_RESPONSE);
    }

    private void reply(String body) {
        when(client.readOutcomes(anyString(), anyString())).thenReturn(ResponseEntity.ok(body));
    }

    private static Map<String, String> queryOf(URI uri) {
        return Arrays.stream(uri.getQuery().split("&")).map(pair -> pair.split("=", 2))
            .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
    }

    private static String envelope(String body) {
        return "{\"dataHeader\":{\"success\":true,\"resultCode\":null,\"resultMessage\":null,\"fieldErrors\":null},\"dataBody\":" + body + "}";
    }

    private static String currencies(String... rows) {
        return envelope("{\"currencies\":[" + String.join(",", rows) + "]}");
    }

    private static String row(String currency, long failed, long approved, Instant lastFailedAt) {
        return row(currency, Long.toString(failed), Long.toString(approved), lastFailedAt);
    }

    private static String row(String currency, String failedJson, String approvedJson, Instant lastFailedAt) {
        return "{\"currency\":\"" + currency + "\",\"failedOrderCount\":" + failedJson + ",\"approvedOrderCount\":" + approvedJson
            + ",\"lastFailedAttemptAt\":" + (lastFailedAt == null ? "null" : "\"" + lastFailedAt + "\"") + "}";
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://payment-service" + PATH, Collections.emptyMap(), null, StandardCharsets.UTF_8, null);
    }

    private static FeignException feignError(int status) {
        var response = feign.Response.builder().status(status).reason("x").request(request())
            .body(("{\"dataHeader\":{\"success\":false,\"resultCode\":\"PAYMENT_OBSERVATION_102\",\"resultMessage\":\"" + MARKER + "\"}}")
                .getBytes(StandardCharsets.UTF_8))
            .headers(Map.of()).build();
        return FeignException.errorStatus("PaymentApprovalOutcomeSourceClient#readOutcomes", response);
    }
}
