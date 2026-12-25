package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.HighValueOrderSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.HighValueOrderSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.HighValueOrderSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.HighValueOrderSourceException.Reason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidate;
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
 * order 고액 주문 원천 (#224) — 경로 · 질의 전달, 응답 계약 검증(실패는 원격 본문 · 주문 아이디 없이 닫힘 — 중복 · 정렬 · 커서 · 창 · 정밀도 위반),
 * 상태 코드별 고정 사유, 서킷 열림 · 분리, 로그에 주문 아이디가 없음.
 */
@ExtendWith(OutputCaptureExtension.class)
class HighValueOrderSourceClientAdapterTest {

    private static final String PATH = "/internal/v1/orders/high-value-review-candidates";
    private static final Instant FROM = Instant.parse("2026-11-17T03:00:00Z");
    private static final Instant CUTOFF = Instant.parse("2026-12-17T02:59:00Z");
    private static final Instant AT = Instant.parse("2026-12-10T01:02:03.123456Z");
    /** 주문 아이디 — 예외 · 로그에 없는지 찾는다. */
    private static final String ORDER = "9007199254740993";
    private static final String NEXT_ORDER = "9007199254740994";
    private static final long MIN_KRW = 1_000_000L;
    private static final long MIN_USD = 100_000L;
    private static final String MARKER = "synthetic-remote-body";

    private final HighValueOrderSourceClient client = mock(HighValueOrderSourceClient.class);
    private final HighValueOrderSourceClientAdapter adapter = new HighValueOrderSourceClientAdapter(client,
        new HighValueOrderSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

    @Test
    void readsOrdersInKeysetOrder() {
        reply(page(false, row(ORDER, AT), row(NEXT_ORDER, AT.minusSeconds(60))));

        var page = adapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, 0L, 50);

        assertThat(page.truncated()).isFalse();
        assertThat(page.candidates()).containsExactly(new HighValueOrderCandidate(Long.parseLong(ORDER), AT),
            new HighValueOrderCandidate(Long.parseLong(NEXT_ORDER), AT.minusSeconds(60)));
        verify(client).readCandidates(FROM.toString(), CUTOFF.toString(), MIN_KRW, MIN_USD, 0L, 50);
    }

    @Test
    void anEmptyPageAFullTruncatedPageAndTheEdgesOfTheWindowAreValid() {
        reply(page(false));
        assertThat(adapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, 0L, 50).candidates()).isEmpty();

        reply(page(true, row(ORDER, FROM), row(NEXT_ORDER, CUTOFF.minusNanos(1_000))));
        var truncated = adapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, Long.parseLong(ORDER) - 1, 2);
        assertThat(truncated.truncated()).isTrue();
        assertThat(truncated.candidates()).hasSize(2);
    }

    @Test
    void unknownFieldsAreIgnored() {
        reply(envelope("{\"candidates\":[{\"orderId\":\"" + ORDER + "\",\"orderedAt\":\"" + AT + "\",\"note\":\"x\"}],\"truncated\":false,\"extra\":1}"));

        assertThat(adapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, 0L, 50).candidates()).containsExactly(new HighValueOrderCandidate(Long.parseLong(ORDER), AT));
    }

    @Test
    void contractViolationsFailClosedWithoutTheRemoteBodyOrTheOrderId(CapturedOutput output) {
        var ok = row(ORDER, AT);
        var oversized = IntStream.rangeClosed(1, 3).mapToObj(index -> row(Integer.toString(index), AT)).toArray(String[]::new);
        var bodies = new ArrayList<String>(List.of(
            "", "null", "[]", "{\"dataHeader\":{\"success\":true}}", page(false, ok) + " {}",
            "{\"dataHeader\":{\"success\":false,\"resultCode\":\"ORDER_085\",\"resultMessage\":\"" + MARKER + "\",\"fieldErrors\":null},\"dataBody\":null}",
            envelope("{\"candidates\":[],\"truncated\":\"false\"}"), envelope("{\"candidates\":null,\"truncated\":false}"),
            envelope("{\"candidates\":[],\"truncated\":false,\"truncated\":true}"),
            // 잘렸는데 상한보다 적음 · 상한보다 많음
            page(true, ok), page(false, oversized),
            // 아이디 형식
            page(false, row("0", AT)), page(false, row("0" + ORDER, AT)), page(false, row("-3", AT)), page(false, row(ORDER + "x", AT)),
            envelope("{\"candidates\":[{\"orderId\":" + ORDER + ",\"orderedAt\":\"" + AT + "\"}],\"truncated\":false}"),
            // 중복 · 내림차순
            page(false, ok, ok), page(false, row(NEXT_ORDER, AT), ok),
            // 시각: 창 밖 · 나노초 · 빠짐
            page(false, row(ORDER, FROM.minusNanos(1_000))), page(false, row(ORDER, CUTOFF)), page(false, row(ORDER, AT.plusNanos(1))),
            envelope("{\"candidates\":[{\"orderId\":\"" + ORDER + "\"}],\"truncated\":false}")));
        for (var body : bodies) {
            reply(body);
            assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, 0L, 2), body).isInstanceOf(HighValueOrderSourceException.class)
                .hasNoCause().hasMessageNotContaining(MARKER).hasMessageNotContaining(ORDER)
                .extracting(error -> ((HighValueOrderSourceException) error).reason()).isEqualTo(Reason.INVALID_RESPONSE);
        }
        // 커서와 같은 아이디(앞 쪽 마지막 주문)가 다시 오면 거절한다.
        reply(page(false, ok));
        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, Long.parseLong(ORDER), 2)).isInstanceOf(HighValueOrderSourceException.class);
        when(client.readCandidates(anyString(), anyString(), anyLong(), anyLong(), anyLong(), anyInt())).thenReturn(ResponseEntity.status(HttpStatus.NO_CONTENT).body(page(false)));
        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, 0L, 2)).isInstanceOf(HighValueOrderSourceException.class);
        when(client.readCandidates(anyString(), anyString(), anyLong(), anyLong(), anyLong(), anyInt())).thenReturn(null);
        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, 0L, 2)).isInstanceOf(HighValueOrderSourceException.class);
        assertThat(output.getAll()).doesNotContain(ORDER).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @CsvSource({"401, UNAUTHENTICATED", "403, FORBIDDEN", "400, REQUEST_REJECTED", "404, REQUEST_REJECTED", "408, UNAVAILABLE", "429, UNAVAILABLE",
        "500, UNAVAILABLE", "503, UNAVAILABLE"})
    void remoteStatusesMapToFixedReasonsWithoutTheRemoteBody(int status, Reason reason, CapturedOutput output) {
        when(client.readCandidates(anyString(), anyString(), anyLong(), anyLong(), anyLong(), anyInt())).thenThrow(feignError(status));

        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, 0L, 50)).isInstanceOf(HighValueOrderSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER)
            .extracting(error -> ((HighValueOrderSourceException) error).reason()).isEqualTo(reason);
        assertThat(output.getAll()).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"transport", "decode"})
    void transportAndDecodeFailuresHideTheCause(String kind) {
        RuntimeException failure = "decode".equals(kind)
            ? new DecodeException(200, MARKER + ORDER, request())
            : new IllegalStateException(MARKER + ORDER);
        when(client.readCandidates(anyString(), anyString(), anyLong(), anyLong(), anyLong(), anyInt())).thenThrow(failure);

        assertThatThrownBy(() -> adapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, 0L, 50)).isInstanceOf(HighValueOrderSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER).hasMessageNotContaining(ORDER)
            .extracting(error -> ((HighValueOrderSourceException) error).reason())
            .isEqualTo("decode".equals(kind) ? Reason.INVALID_RESPONSE : Reason.UNAVAILABLE);
    }

    @Test
    void anOpenCircuitFailsWithoutCallingOrder() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("order-high-value-orders").transitionToOpenState();
        var openAdapter = new HighValueOrderSourceClientAdapter(client, new HighValueOrderSourceInternalResponseSupport(registry));

        assertThatThrownBy(() -> openAdapter.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, 0L, 50)).isInstanceOf(HighValueOrderSourceException.class).hasNoCause()
            .extracting(error -> ((HighValueOrderSourceException) error).reason()).isEqualTo(Reason.UNAVAILABLE);
        verify(client, never()).readCandidates(anyString(), anyString(), anyLong(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void theOtherOrderSourceCircuitsAreSeparate() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("order-unresolved-returns").transitionToOpenState();
        registry.circuitBreaker("order-repeated-cancellations").transitionToOpenState();
        registry.circuitBreaker("fulfillment-evidence-order").transitionToOpenState();
        var separate = new HighValueOrderSourceClientAdapter(client, new HighValueOrderSourceInternalResponseSupport(registry));
        reply(page(false));

        assertThat(separate.readCandidates(FROM, CUTOFF, MIN_KRW, MIN_USD, 0L, 50).candidates()).isEmpty();
    }

    @Test
    void feignSendsTheWindowMinimumsCursorAndLimitOnTheInternalPath() {
        var requests = new ArrayList<URI>();
        var feignClient = Feign.builder().contract(new SpringMvcContract())
            .client((request, options) -> {
                requests.add(URI.create(request.url()));
                return feign.Response.builder().status(200).request(request).build();
            })
            .decoder((response, type) -> ResponseEntity.ok(page(false)))
            .target(HighValueOrderSourceClient.class, "http://order-service");
        var transportAdapter = new HighValueOrderSourceClientAdapter(feignClient,
            new HighValueOrderSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));
        var from = Instant.parse("2026-11-17T03:00:00.000001Z");

        assertThat(transportAdapter.readCandidates(from, CUTOFF, MIN_KRW, MIN_USD, 42L, 50).candidates()).isEmpty();

        assertThat(requests).singleElement().satisfies(uri -> {
            assertThat(uri.getPath()).isEqualTo(PATH);
            assertThat(queryOf(uri)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "fromInclusive", "2026-11-17T03:00:00.000001Z", "cutoffExclusive", "2026-12-17T02:59:00Z",
                "minKrwAmount", "1000000", "minUsdAmount", "100000", "afterOrderId", "42", "limit", "50"));
        });
    }

    private void reply(String body) {
        when(client.readCandidates(anyString(), anyString(), anyLong(), anyLong(), anyLong(), anyInt())).thenReturn(ResponseEntity.ok(body));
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

    private static String row(String orderId, Instant orderedAt) {
        return "{\"orderId\":\"" + orderId + "\",\"orderedAt\":\"" + orderedAt + "\"}";
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://order-service" + PATH, Collections.emptyMap(), null, StandardCharsets.UTF_8, null);
    }

    private static FeignException feignError(int status) {
        var response = feign.Response.builder().status(status).reason("x").request(request())
            .body(("{\"dataHeader\":{\"success\":false,\"resultCode\":\"ORDER_084\",\"resultMessage\":\"" + MARKER + "\"}}")
                .getBytes(StandardCharsets.UTF_8))
            .headers(Map.of()).build();
        return FeignException.errorStatus("HighValueOrderSourceClient#readCandidates", response);
    }
}
