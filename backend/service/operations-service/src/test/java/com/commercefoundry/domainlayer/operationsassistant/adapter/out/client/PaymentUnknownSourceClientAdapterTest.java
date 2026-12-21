package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.PaymentUnknownSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.PaymentUnknownSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentUnknownSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentUnknownSourceException.Reason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Cursor;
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
import java.util.stream.IntStream;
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
 * payment 결과 미확정 결제 후보 원천 (#224 P3-1 PR-C) — 경로 · 질의 전달, 응답 계약 검증(실패는 원격 본문 · 결제 아이디 없이 닫힘, 모르는 사유 포함),
 * 상태 코드별 고정 사유, 서킷 오픈, 로그에 결제 아이디가 없음.
 */
@ExtendWith(OutputCaptureExtension.class)
class PaymentUnknownSourceClientAdapterTest {

    private static final String PATH = "/internal/v1/payment-observations/unknown-candidates";
    private static final Instant FROM = Instant.parse("2026-09-18T02:59:00Z");
    private static final Instant CUTOFF = Instant.parse("2026-12-17T02:59:00Z");
    private static final Instant AT = Instant.parse("2026-12-10T01:02:03.123456Z");
    /** 결제 아이디(PG 주문번호와 같은 값) — 예외 · 로그에 없는지 찾는다. */
    private static final String PAYMENT = "9007199254740993";
    private static final String NEXT_PAYMENT = "9007199254740994";
    private static final String MARKER = "synthetic-remote-body";

    private final PaymentUnknownSourceClient client = mock(PaymentUnknownSourceClient.class);
    private final PaymentUnknownSourceClientAdapter adapter = new PaymentUnknownSourceClientAdapter(client,
        new PaymentUnknownSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

    @Test
    void readsEveryContractReasonInOrder() {
        var reasons = PaymentUnknownCandidate.Reason.values();
        var rows = IntStream.range(0, reasons.length)
            .mapToObj(index -> row(Long.toString(9_007_199_254_740_993L + index), AT.plusSeconds(index), reasons[index].name())).toArray(String[]::new);
        reply(page(false, rows));

        var page = adapter.readCandidates(FROM, CUTOFF, 50, null);

        assertThat(page.truncated()).isFalse();
        assertThat(page.candidates().getLast().approvalStartedAt()).isEqualTo(AT.plusSeconds(reasons.length - 1));
        assertThat(page.candidates()).extracting(PaymentUnknownCandidate::unknownReason).containsExactly(reasons);
        assertThat(page.candidates().getFirst()).isEqualTo(new PaymentUnknownCandidate(Long.parseLong(PAYMENT), AT, PaymentUnknownCandidate.Reason.TIMEOUT));
        verify(client).readCandidates(FROM.toString(), CUTOFF.toString(), 50, null, null);
    }

    @Test
    void anEmptyPageAFullTruncatedPageAndSameInstantRowsAreValid() {
        reply(page(false));
        assertThat(adapter.readCandidates(FROM, CUTOFF, 50, null).candidates()).isEmpty();

        reply(page(true, row(PAYMENT, AT, "MANUAL_REVIEW"), row(NEXT_PAYMENT, AT, "TIMEOUT")));
        var truncated = adapter.readCandidates(FROM, CUTOFF, 2, null);
        assertThat(truncated.truncated()).isTrue();
        assertThat(truncated.candidates()).hasSize(2);
        assertThat(truncated.candidates().getLast().approvalStartedAt()).isEqualTo(AT);
    }

    @Test
    void unknownFieldsAreIgnored() {
        reply(envelope("{\"candidates\":[{\"paymentId\":\"" + PAYMENT + "\",\"approvalStartedAt\":\"" + AT
            + "\",\"unknownReason\":\"TIMEOUT\",\"note\":\"x\"}],\"truncated\":false,\"extra\":1}"));

        assertThat(adapter.readCandidates(FROM, CUTOFF, 50, null).candidates())
            .containsExactly(new PaymentUnknownCandidate(Long.parseLong(PAYMENT), AT, PaymentUnknownCandidate.Reason.TIMEOUT));
    }

    @Test
    void aContinuationMustBeginStrictlyAfterTheRequestedCursor(CapturedOutput output) {
        var after = new Cursor(AT, Long.parseLong(PAYMENT));
        var next = row(NEXT_PAYMENT, AT, "TIMEOUT");
        var later = row("1", AT.plusNanos(1_000), "TIMEOUT");
        reply(page(false, next, later));
        assertThat(adapter.readCandidates(FROM, CUTOFF, 2, after).candidates()).extracting(PaymentUnknownCandidate::paymentId)
            .containsExactly(Long.parseLong(NEXT_PAYMENT), 1L);
        verify(client).readCandidates(FROM.toString(), CUTOFF.toString(), 2, AT.toString(), PAYMENT);

        for (var repeated : List.of(row(PAYMENT, AT.minusNanos(1_000), "TIMEOUT"), row("1", AT, "TIMEOUT"), row(PAYMENT, AT, "TIMEOUT"))) {
            reply(page(true, repeated, next));
            assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 2, after)).isInstanceOf(PaymentUnknownSourceException.class)
                .hasNoCause().hasMessageNotContaining(PAYMENT)
                .extracting(error -> ((PaymentUnknownSourceException) error).reason()).isEqualTo(Reason.INVALID_RESPONSE);
        }
        assertThat(output.getAll()).doesNotContain(PAYMENT);
    }

    @Test
    void contractViolationsFailClosedWithoutTheRemoteBodyOrThePaymentId(CapturedOutput output) {
        var ok = row(PAYMENT, AT, "TIMEOUT");
        var oversized = IntStream.rangeClosed(1, 3).mapToObj(index -> row(Long.toString(index), AT, "TIMEOUT")).toArray(String[]::new);
        var bodies = new ArrayList<String>(List.of(
            "", "null", "[]", "{\"dataHeader\":{\"success\":true}}", page(false, ok) + " {}",
            "{\"dataHeader\":{\"success\":false,\"resultCode\":\"PAYMENT_OBSERVATION_001\",\"resultMessage\":\"" + MARKER
                + "\",\"fieldErrors\":null},\"dataBody\":null}",
            envelope("{\"candidates\":[],\"truncated\":\"false\"}"), envelope("{\"candidates\":null,\"truncated\":false}"),
            envelope("{\"candidates\":[],\"truncated\":false,\"truncated\":true}"),
            page(true, ok), page(false, oversized),
            page(false, row("0", AT, "TIMEOUT")), page(false, row("0" + PAYMENT, AT, "TIMEOUT")),
            page(false, row("-3", AT, "TIMEOUT")), page(false, row(PAYMENT + "x", AT, "TIMEOUT")),
            // 모르는 사유 · 소문자 사유는 계약 위반이다 — 판정을 지어내지 않는다.
            page(false, row(PAYMENT, AT, "NETWORK_ERROR")), page(false, row(PAYMENT, AT, "manual_review")),
            envelope("{\"candidates\":[{\"paymentId\":\"" + PAYMENT + "\",\"approvalStartedAt\":\"" + AT + "\",\"unknownReason\":null}],\"truncated\":false}"),
            envelope("{\"candidates\":[{\"paymentId\":\"" + PAYMENT + "\",\"approvalStartedAt\":\"" + AT + "\"}],\"truncated\":false}"),
            envelope("{\"candidates\":[{\"paymentId\":" + PAYMENT + ",\"approvalStartedAt\":\"" + AT + "\",\"unknownReason\":\"TIMEOUT\"}],\"truncated\":false}"),
            envelope("{\"candidates\":[{\"paymentId\":\"" + PAYMENT + "\",\"unknownReason\":\"TIMEOUT\"}],\"truncated\":false}"),
            page(false, row(PAYMENT, FROM.minusNanos(1_000), "TIMEOUT")), page(false, row(PAYMENT, CUTOFF, "TIMEOUT")),
            page(false, row(PAYMENT, AT.plusNanos(1), "TIMEOUT")),
            page(false, row(NEXT_PAYMENT, AT, "TIMEOUT"), row(PAYMENT, AT, "TIMEOUT")),
            page(false, row(PAYMENT, AT.plusSeconds(1), "TIMEOUT"), row(NEXT_PAYMENT, AT, "TIMEOUT")),
            page(false, ok, ok)));
        for (var body : bodies) {
            reply(body);
            assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 2, null), body).isInstanceOf(PaymentUnknownSourceException.class)
                .hasNoCause().hasMessageNotContaining(MARKER).hasMessageNotContaining(PAYMENT)
                .extracting(error -> ((PaymentUnknownSourceException) error).reason()).isEqualTo(Reason.INVALID_RESPONSE);
        }
        when(client.readCandidates(anyString(), anyString(), anyInt(), any(), any())).thenReturn(ResponseEntity.status(HttpStatus.NO_CONTENT).body(page(false)));
        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 2, null)).isInstanceOf(PaymentUnknownSourceException.class);
        when(client.readCandidates(anyString(), anyString(), anyInt(), any(), any())).thenReturn(null);
        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 2, null)).isInstanceOf(PaymentUnknownSourceException.class);
        assertThat(output.getAll()).doesNotContain(PAYMENT).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @CsvSource({"401, UNAUTHENTICATED", "403, FORBIDDEN", "400, REQUEST_REJECTED", "404, REQUEST_REJECTED", "408, UNAVAILABLE", "429, UNAVAILABLE",
        "500, UNAVAILABLE", "503, UNAVAILABLE"})
    void remoteStatusesMapToFixedReasonsWithoutTheRemoteBody(int status, Reason reason, CapturedOutput output) {
        when(client.readCandidates(anyString(), anyString(), anyInt(), any(), any())).thenThrow(feignError(status));

        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 50, null)).isInstanceOf(PaymentUnknownSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER)
            .extracting(error -> ((PaymentUnknownSourceException) error).reason()).isEqualTo(reason);
        assertThat(output.getAll()).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"transport", "decode"})
    void transportAndDecodeFailuresHideTheCause(String kind) {
        RuntimeException failure = "decode".equals(kind)
            ? new DecodeException(200, MARKER + PAYMENT, request())
            : new IllegalStateException(MARKER + PAYMENT);
        when(client.readCandidates(anyString(), anyString(), anyInt(), any(), any())).thenThrow(failure);

        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 50, null)).isInstanceOf(PaymentUnknownSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER).hasMessageNotContaining(PAYMENT)
            .extracting(error -> ((PaymentUnknownSourceException) error).reason())
            .isEqualTo("decode".equals(kind) ? Reason.INVALID_RESPONSE : Reason.UNAVAILABLE);
    }

    @Test
    void anOpenCircuitFailsWithoutCallingPayment() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("payment-unknown-candidates").transitionToOpenState();
        var openAdapter = new PaymentUnknownSourceClientAdapter(client, new PaymentUnknownSourceInternalResponseSupport(registry));

        assertThatThrownBy(() -> openAdapter.readCandidates(FROM, CUTOFF, 50, null)).isInstanceOf(PaymentUnknownSourceException.class).hasNoCause()
            .extracting(error -> ((PaymentUnknownSourceException) error).reason()).isEqualTo(Reason.UNAVAILABLE);
        verify(client, never()).readCandidates(anyString(), anyString(), anyInt(), any(), any());
    }

    @Test
    void theAnomalyAlertCircuitIsSeparate() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("payment-service").transitionToOpenState();
        var separate = new PaymentUnknownSourceClientAdapter(client, new PaymentUnknownSourceInternalResponseSupport(registry));
        reply(page(false));

        assertThat(separate.readCandidates(FROM, CUTOFF, 50, null).candidates()).isEmpty();
    }

    @Test
    void feignSendsTheSameWindowAndLimitWithTheCursorPairOnlyOnContinuation() {
        var requests = new ArrayList<URI>();
        var feignClient = Feign.builder().contract(new SpringMvcContract())
            .client((request, options) -> {
                requests.add(URI.create(request.url()));
                return feign.Response.builder().status(200).request(request).build();
            })
            .decoder((response, type) -> ResponseEntity.ok(page(false)))
            .target(PaymentUnknownSourceClient.class, "http://payment-service");
        var transportAdapter = new PaymentUnknownSourceClientAdapter(feignClient,
            new PaymentUnknownSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));
        var from = Instant.parse("2026-09-18T02:59:00.000001Z");

        assertThat(transportAdapter.readCandidates(from, CUTOFF, 50, null).candidates()).isEmpty();
        assertThat(transportAdapter.readCandidates(from, CUTOFF, 50, new Cursor(AT, Long.parseLong(PAYMENT))).candidates()).isEmpty();

        assertThat(requests).extracting(URI::getPath).containsExactly(PATH, PATH);
        assertThat(queryOf(requests.getFirst())).containsExactlyInAnyOrderEntriesOf(Map.of(
            "fromInclusive", from.toString(), "cutoffExclusive", CUTOFF.toString(), "limit", "50"));
        assertThat(queryOf(requests.getLast())).containsExactlyInAnyOrderEntriesOf(Map.of(
            "fromInclusive", from.toString(), "cutoffExclusive", CUTOFF.toString(), "limit", "50",
            "afterApprovalStartedAt", AT.toString(), "afterPaymentId", PAYMENT));
    }

    private void reply(String body) {
        when(client.readCandidates(anyString(), anyString(), anyInt(), any(), any())).thenReturn(ResponseEntity.ok(body));
    }

    private static Map<String, String> queryOf(URI uri) {
        return Arrays.stream(uri.getQuery().split("&")).map(pair -> pair.split("=", 2))
            .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
    }

    private static String envelope(String body) {
        return "{\"dataHeader\":{\"success\":true,\"resultCode\":null,\"resultMessage\":null,\"fieldErrors\":null},\"dataBody\":" + body + "}";
    }

    private static String page(boolean truncated, String... rows) {
        return envelope("{\"candidates\":[" + String.join(",", rows) + "],\"truncated\":" + truncated + "}");
    }

    private static String row(String paymentId, Instant approvalStartedAt, String reason) {
        return "{\"paymentId\":\"" + paymentId + "\",\"approvalStartedAt\":\"" + approvalStartedAt + "\",\"unknownReason\":\"" + reason + "\"}";
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://payment-service" + PATH, Collections.emptyMap(), null, StandardCharsets.UTF_8, null);
    }

    private static FeignException feignError(int status) {
        var response = feign.Response.builder().status(status).reason("x").request(request())
            .body(("{\"dataHeader\":{\"success\":false,\"resultCode\":\"PAYMENT_OBSERVATION_101\",\"resultMessage\":\"" + MARKER + "\"}}")
                .getBytes(StandardCharsets.UTF_8))
            .headers(Map.of()).build();
        return FeignException.errorStatus("PaymentUnknownSourceClient#readCandidates", response);
    }
}
