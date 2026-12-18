package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.UnresolvedReturnSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.UnresolvedReturnSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.UnresolvedReturnSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.UnresolvedReturnSourceException.Reason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * order 미처리 반품 검토 후보 원천 (#224 P2, {@code api-design-guide.md} §1-5f) — 경로 · 질의 전달, 응답 계약 검증(실패는 원격 본문 없이 닫힘),
 * 상태 코드별 사유, 서킷 오픈.
 */
class UnresolvedReturnSourceClientAdapterTest {

    private static final String PATH = "/internal/v1/claims/unresolved-return-review-candidates";
    private static final Instant FROM = Instant.parse("2026-11-16T02:59:00Z");
    private static final Instant CUTOFF = Instant.parse("2026-12-17T02:59:00Z");
    private static final Instant AT = Instant.parse("2026-12-10T01:02:03.123456Z");
    private static final String CLAIM = "9007199254740993";
    private static final String NEXT_CLAIM = "9007199254740994";
    private static final String ORDER = "9007199254741993";
    private static final String MARKER = "synthetic-remote-body";

    private final UnresolvedReturnSourceClient client = mock(UnresolvedReturnSourceClient.class);
    private final UnresolvedReturnSourceClientAdapter adapter = new UnresolvedReturnSourceClientAdapter(client,
        new UnresolvedReturnSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

    @Test
    void readsEveryContractStatusInOrderWithNullableTimes() {
        reply(page(false,
            row(CLAIM, "REQUESTED", AT, null, 0, null),
            row(NEXT_CLAIM, "APPROVED", AT, AT.plusSeconds(60), 0, null),
            row("9007199254740995", "REFUNDED", AT.plusSeconds(1), AT.plusSeconds(61), 1, AT.plusSeconds(120)),
            row("9007199254740996", "REFUND_FAILED", AT.plusSeconds(2), AT.plusSeconds(62), 5, null),
            row("9007199254740997", "RESTORATION_FAILED", AT.plusSeconds(3), AT.plusSeconds(63), 5, null)));

        var page = adapter.readCandidates(FROM, CUTOFF, 50);

        assertThat(page.truncated()).isFalse();
        assertThat(page.lastRequestedAt()).isEqualTo(AT.plusSeconds(3));
        assertThat(page.candidates()).containsExactly(
            new UnresolvedReturnCandidate(Long.parseLong(CLAIM), Status.REQUESTED, AT, null),
            new UnresolvedReturnCandidate(Long.parseLong(NEXT_CLAIM), Status.APPROVED, AT, AT.plusSeconds(60)),
            new UnresolvedReturnCandidate(9_007_199_254_740_995L, Status.REFUNDED, AT.plusSeconds(1), AT.plusSeconds(61)),
            new UnresolvedReturnCandidate(9_007_199_254_740_996L, Status.REFUND_FAILED, AT.plusSeconds(2), AT.plusSeconds(62)),
            new UnresolvedReturnCandidate(9_007_199_254_740_997L, Status.RESTORATION_FAILED, AT.plusSeconds(3), AT.plusSeconds(63)));
        verify(client).readCandidates(FROM.toString(), CUTOFF.toString(), 50);
    }

    @Test
    void anEmptyPageAndAFullTruncatedPageAreBothValid() {
        reply(page(false));
        assertThat(adapter.readCandidates(FROM, CUTOFF, 50).candidates()).isEmpty();

        reply(page(true, row(CLAIM, "REQUESTED", AT, null, 0, null), row(NEXT_CLAIM, "REQUESTED", AT, null, 0, null)));
        var truncated = adapter.readCandidates(FROM, CUTOFF, 2);
        assertThat(truncated.truncated()).isTrue();
        assertThat(truncated.candidates()).hasSize(2);
    }

    @Test
    void unknownFieldsAreIgnoredAndMissingOptionalTimesAreNull() {
        reply(envelope("{\"candidates\":[{\"claimId\":\"" + CLAIM + "\",\"orderId\":\"" + ORDER + "\",\"status\":\"REQUESTED\",\"requestedAt\":\""
            + AT + "\",\"attemptCount\":0,\"note\":\"x\"}],\"truncated\":false,\"extra\":1}"));

        assertThat(adapter.readCandidates(FROM, CUTOFF, 50).candidates())
            .containsExactly(new UnresolvedReturnCandidate(Long.parseLong(CLAIM), Status.REQUESTED, AT, null));
    }

    @Test
    void contractViolationsFailClosedWithoutTheRemoteBody() {
        var ok = row(CLAIM, "REQUESTED", AT, null, 0, null);
        var oversized = IntStream.rangeClosed(1, 3).mapToObj(index -> row(Long.toString(index), "REQUESTED", AT, null, 0, null)).toArray(String[]::new);
        var bodies = new ArrayList<String>(List.of(
            "", "null", "[]", "{\"dataHeader\":{\"success\":true}}", page(false, ok) + " {}",
            "{\"dataHeader\":{\"success\":false,\"resultCode\":\"ORDER_073\",\"resultMessage\":\"" + MARKER + "\",\"fieldErrors\":null},\"dataBody\":null}",
            envelope("{\"candidates\":[],\"truncated\":\"false\"}"), envelope("{\"candidates\":null,\"truncated\":false}"),
            envelope("{\"candidates\":[],\"truncated\":false,\"truncated\":true}"),
            page(true, ok), page(false, oversized),
            page(false, row("0", "REQUESTED", AT, null, 0, null)), page(false, row("01", "REQUESTED", AT, null, 0, null)),
            page(false, row("-3", "REQUESTED", AT, null, 0, null)), page(false, row(MARKER, "REQUESTED", AT, null, 0, null)),
            page(false, row(CLAIM, "REJECTED", AT, null, 0, null)), page(false, row(CLAIM, "COMPLETED", AT, null, 0, null)),
            page(false, row(CLAIM, "REQUESTED", FROM.minusNanos(1_000), null, 0, null)), page(false, row(CLAIM, "REQUESTED", CUTOFF, null, 0, null)),
            page(false, row(CLAIM, "REQUESTED", AT.plusNanos(1), null, 0, null)),
            page(false, row(CLAIM, "APPROVED", AT, AT.plusNanos(1), 0, null)),
            page(false, row(CLAIM, "REQUESTED", AT, null, -1, null)),
            page(false, row(NEXT_CLAIM, "REQUESTED", AT, null, 0, null), row(CLAIM, "REQUESTED", AT, null, 0, null)),
            page(false, row(CLAIM, "REQUESTED", AT.plusSeconds(1), null, 0, null), row(NEXT_CLAIM, "REQUESTED", AT, null, 0, null)),
            page(false, ok, ok),
            envelope("{\"candidates\":[{\"claimId\":" + CLAIM + ",\"orderId\":\"" + ORDER + "\",\"status\":\"REQUESTED\",\"requestedAt\":\"" + AT
                + "\",\"approvedAt\":null,\"attemptCount\":0,\"nextAttemptAt\":null}],\"truncated\":false}"),
            envelope("{\"candidates\":[{\"claimId\":\"" + CLAIM + "\",\"status\":\"REQUESTED\",\"requestedAt\":\"" + AT
                + "\",\"approvedAt\":null,\"attemptCount\":0,\"nextAttemptAt\":null}],\"truncated\":false}"),
            envelope("{\"candidates\":[{\"claimId\":\"" + CLAIM + "\",\"orderId\":\"" + ORDER + "\",\"status\":\"REQUESTED\",\"requestedAt\":\"" + AT
                + "\",\"approvedAt\":null,\"attemptCount\":1.5,\"nextAttemptAt\":null}],\"truncated\":false}")));
        for (var body : bodies) {
            reply(body);
            assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 2), body).isInstanceOf(UnresolvedReturnSourceException.class)
                .hasNoCause().hasMessageNotContaining(MARKER)
                .extracting(error -> ((UnresolvedReturnSourceException) error).reason()).isEqualTo(Reason.INVALID_RESPONSE);
        }
        when(client.readCandidates(anyString(), anyString(), anyInt())).thenReturn(ResponseEntity.status(HttpStatus.NO_CONTENT).body(page(false)));
        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 2)).isInstanceOf(UnresolvedReturnSourceException.class);
        when(client.readCandidates(anyString(), anyString(), anyInt())).thenReturn(null);
        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 2)).isInstanceOf(UnresolvedReturnSourceException.class);
    }

    @ParameterizedTest
    @CsvSource({"401, UNAUTHENTICATED", "403, FORBIDDEN", "400, REQUEST_REJECTED", "404, REQUEST_REJECTED", "408, UNAVAILABLE", "429, UNAVAILABLE",
        "500, UNAVAILABLE", "503, UNAVAILABLE"})
    void remoteStatusesMapToFixedReasonsWithoutTheRemoteBody(int status, Reason reason) {
        when(client.readCandidates(anyString(), anyString(), anyInt())).thenThrow(feignError(status));

        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 50)).isInstanceOf(UnresolvedReturnSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER)
            .extracting(error -> ((UnresolvedReturnSourceException) error).reason()).isEqualTo(reason);
    }

    @ParameterizedTest
    @ValueSource(strings = {"transport", "decode"})
    void transportAndDecodeFailuresHideTheCause(String kind) {
        RuntimeException failure = "decode".equals(kind)
            ? new DecodeException(200, MARKER, request())
            : new IllegalStateException(MARKER);
        when(client.readCandidates(anyString(), anyString(), anyInt())).thenThrow(failure);

        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, 50)).isInstanceOf(UnresolvedReturnSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER)
            .extracting(error -> ((UnresolvedReturnSourceException) error).reason())
            .isEqualTo("decode".equals(kind) ? Reason.INVALID_RESPONSE : Reason.UNAVAILABLE);
    }

    @Test
    void anOpenCircuitFailsWithoutCallingOrder() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("order-unresolved-returns").transitionToOpenState();
        var openAdapter = new UnresolvedReturnSourceClientAdapter(client, new UnresolvedReturnSourceInternalResponseSupport(registry));

        assertThatThrownBy(() -> openAdapter.readCandidates(FROM, CUTOFF, 50)).isInstanceOf(UnresolvedReturnSourceException.class).hasNoCause()
            .extracting(error -> ((UnresolvedReturnSourceException) error).reason()).isEqualTo(Reason.UNAVAILABLE);
        verify(client, never()).readCandidates(anyString(), anyString(), anyInt());
    }

    @Test
    void feignSendsTheWindowAndLimitOnTheInternalPath() {
        var requests = new ArrayList<URI>();
        var feignClient = Feign.builder().contract(new SpringMvcContract())
            .client((request, options) -> {
                requests.add(URI.create(request.url()));
                return feign.Response.builder().status(200).request(request).build();
            })
            .decoder((response, type) -> ResponseEntity.ok(page(false)))
            .target(UnresolvedReturnSourceClient.class, "http://order-service");
        var transportAdapter = new UnresolvedReturnSourceClientAdapter(feignClient,
            new UnresolvedReturnSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));
        var from = Instant.parse("2026-11-16T02:59:00.000001Z");

        assertThat(transportAdapter.readCandidates(from, CUTOFF, 50).candidates()).isEmpty();

        assertThat(requests).singleElement().satisfies(uri -> {
            assertThat(uri.getPath()).isEqualTo(PATH);
            var query = queryOf(uri);
            assertThat(query).containsExactlyInAnyOrderEntriesOf(Map.of(
                "fromInclusive", "2026-11-16T02:59:00.000001Z", "cutoffExclusive", "2026-12-17T02:59:00Z", "limit", "50"));
        });
    }

    private void reply(String body) {
        when(client.readCandidates(anyString(), anyString(), anyInt())).thenReturn(ResponseEntity.ok(body));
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

    private static String row(String claimId, String status, Instant requestedAt, Instant approvedAt, int attemptCount, Instant nextAttemptAt) {
        return "{\"claimId\":\"" + claimId + "\",\"orderId\":\"" + ORDER + "\",\"status\":\"" + status + "\",\"requestedAt\":\"" + requestedAt
            + "\",\"approvedAt\":" + quoted(approvedAt) + ",\"attemptCount\":" + attemptCount + ",\"nextAttemptAt\":" + quoted(nextAttemptAt) + "}";
    }

    private static String quoted(Instant value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://order-service" + PATH, Collections.emptyMap(), null, StandardCharsets.UTF_8, null);
    }

    private static FeignException feignError(int status) {
        var response = feign.Response.builder().status(status).reason("x").request(request())
            .body(("{\"dataHeader\":{\"success\":false,\"resultCode\":\"ORDER_073\",\"resultMessage\":\"" + MARKER + "\"}}").getBytes(StandardCharsets.UTF_8))
            .headers(Map.of()).build();
        return FeignException.errorStatus("UnresolvedReturnSourceClient#readCandidates", response);
    }
}
