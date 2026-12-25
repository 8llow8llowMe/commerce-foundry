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

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.SharedShippingAddressSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.SharedShippingAddressSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.SharedShippingAddressSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.SharedShippingAddressSourceException.Reason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroup;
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
import java.util.stream.LongStream;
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
 * order 같은 배송지 묶음 원천 (#224) — 경로 · 질의 전달, 응답 계약 검증(실패는 원격 본문 · 대표 주문 아이디 없이 닫힘 — 중복 · 정렬 · 커서 · 하한 · 창 · 정밀도 위반),
 * 상태 코드별 고정 사유, 서킷 열림 · 분리, 로그에 대표 주문 아이디가 없음.
 */
@ExtendWith(OutputCaptureExtension.class)
class SharedShippingAddressSourceClientAdapterTest {

    private static final String PATH = "/internal/v1/orders/shared-shipping-address-groups";
    private static final Instant FROM = Instant.parse("2026-11-17T03:00:00Z");
    private static final Instant CUTOFF = Instant.parse("2026-12-17T02:59:00Z");
    private static final Instant AT = Instant.parse("2026-12-10T01:02:03.123456Z");
    /** 대표 주문 아이디 — 예외 · 로그에 없는지 찾는다. */
    private static final String ORDER = "9007199254740993";
    private static final String NEXT_ORDER = "9007199254740994";
    private static final String MARKER = "synthetic-remote-body";

    private final SharedShippingAddressSourceClient client = mock(SharedShippingAddressSourceClient.class);
    private final SharedShippingAddressSourceClientAdapter adapter = new SharedShippingAddressSourceClientAdapter(client,
        new SharedShippingAddressSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

    @Test
    void readsGroupsInKeysetOrder() {
        reply(page(false, row(ORDER, 3, AT), row(NEXT_ORDER, 12, AT.minusSeconds(60))));

        var page = adapter.readGroups(FROM, CUTOFF, 3, 0L, 50);

        assertThat(page.truncated()).isFalse();
        assertThat(page.groups()).containsExactly(new SharedShippingAddressGroup(Long.parseLong(ORDER), 3, AT),
            new SharedShippingAddressGroup(Long.parseLong(NEXT_ORDER), 12, AT.minusSeconds(60)));
        verify(client).readGroups(FROM.toString(), CUTOFF.toString(), 3, 0L, 50);
    }

    @ParameterizedTest
    @ValueSource(longs = {Integer.MAX_VALUE + 1L, 9_007_199_254_740_993L, Long.MAX_VALUE})
    void readsLongMemberCountsExactly(long memberCount) {
        reply(page(false, row(NEXT_ORDER, memberCount, AT)));

        var page = adapter.readGroups(FROM, CUTOFF, 3, 0L, 50);

        assertThat(page.groups()).singleElement().satisfies(group -> assertThat(group.memberCount()).isEqualTo(memberCount));
    }

    @Test
    void anEmptyPageAFullTruncatedPageAndTheEdgesOfTheWindowAreValid() {
        reply(page(false));
        assertThat(adapter.readGroups(FROM, CUTOFF, 3, 0L, 50).groups()).isEmpty();

        reply(page(true, row(ORDER, 3, FROM), row(NEXT_ORDER, 4, CUTOFF.minusNanos(1_000))));
        var truncated = adapter.readGroups(FROM, CUTOFF, 3, Long.parseLong(ORDER) - 1, 2);
        assertThat(truncated.truncated()).isTrue();
        assertThat(truncated.groups()).hasSize(2);
    }

    /** 스캔이 실제로 쓰는 쪽 크기 — 500묶음이 가득 찬 잘린 쪽을 그대로 받고, 하나라도 많으면 거절한다. */
    @Test
    void aFullPageOfFiveHundredGroupsIsAcceptedAndOneMoreIsRejected() {
        var rows = LongStream.rangeClosed(1, 501).mapToObj(index -> row(Long.toString(index), 3, AT)).toList();
        reply(page(true, rows.subList(0, 500).toArray(String[]::new)));

        var page = adapter.readGroups(FROM, CUTOFF, 3, 0L, 500);

        assertThat(page.truncated()).isTrue();
        assertThat(page.groups()).hasSize(500);
        assertThat(page.groups().getLast().representativeOrderId()).isEqualTo(500);

        reply(page(false, rows.toArray(String[]::new)));
        assertThatThrownBy(() -> adapter.readGroups(FROM, CUTOFF, 3, 0L, 500)).isInstanceOf(SharedShippingAddressSourceException.class);
    }

    @Test
    void unknownFieldsAreIgnored() {
        reply(envelope("{\"groups\":[{\"representativeOrderId\":\"" + ORDER + "\",\"memberCount\":3,\"lastOrderedAt\":\"" + AT
            + "\",\"note\":\"x\"}],\"truncated\":false,\"extra\":1}"));

        assertThat(adapter.readGroups(FROM, CUTOFF, 3, 0L, 50).groups()).containsExactly(new SharedShippingAddressGroup(Long.parseLong(ORDER), 3, AT));
    }

    @Test
    void contractViolationsFailClosedWithoutTheRemoteBodyOrTheOrderId(CapturedOutput output) {
        var ok = row(ORDER, 3, AT);
        var oversized = IntStream.rangeClosed(1, 3).mapToObj(index -> row(Long.toString(index), 3, AT)).toArray(String[]::new);
        var bodies = new ArrayList<String>(List.of(
            "", "null", "[]", "{\"dataHeader\":{\"success\":true}}", page(false, ok) + " {}",
            "{\"dataHeader\":{\"success\":false,\"resultCode\":\"ORDER_087\",\"resultMessage\":\"" + MARKER + "\",\"fieldErrors\":null},\"dataBody\":null}",
            envelope("{\"groups\":[],\"truncated\":\"false\"}"), envelope("{\"groups\":null,\"truncated\":false}"),
            envelope("{\"groups\":[],\"truncated\":false,\"truncated\":true}"),
            // 잘렸는데 상한보다 적음 · 상한보다 많음
            page(true, ok), page(false, oversized),
            // 아이디 형식
            page(false, row("0", 3, AT)), page(false, row("0" + ORDER, 3, AT)), page(false, row("-3", 3, AT)), page(false, row(ORDER + "x", 3, AT)),
            envelope("{\"groups\":[{\"representativeOrderId\":" + ORDER + ",\"memberCount\":3,\"lastOrderedAt\":\"" + AT + "\"}],\"truncated\":false}"),
            // 중복 · 내림차순 · 커서 이하
            page(false, ok, ok), page(false, row(NEXT_ORDER, 3, AT), row(ORDER, 3, AT)),
            // 하한 미만 · 정수 아님 · 문자열 · long 범위 초과 · 빠짐
            page(false, row(ORDER, 2, AT)), page(false, row(ORDER, -3, AT)),
            page(false, row(ORDER, "3.0", AT)), page(false, row(ORDER, "3.5", AT)), page(false, row(ORDER, "true", AT)),
            page(false, row(ORDER, "\"3\"", AT)), page(false, row(ORDER, "9223372036854775808", AT)),
            // 2^64 + 3을 범위 확인 없이 long으로 변환하면 하한인 3이 된다.
            page(false, row(ORDER, "18446744073709551619", AT)),
            envelope("{\"groups\":[{\"representativeOrderId\":\"" + ORDER + "\",\"lastOrderedAt\":\"" + AT + "\"}],\"truncated\":false}"),
            // 시각: 창 밖 · 나노초 · 빠짐
            page(false, row(ORDER, 3, FROM.minusNanos(1_000))), page(false, row(ORDER, 3, CUTOFF)), page(false, row(ORDER, 3, AT.plusNanos(1))),
            envelope("{\"groups\":[{\"representativeOrderId\":\"" + ORDER + "\",\"memberCount\":3}],\"truncated\":false}")));
        for (var body : bodies) {
            reply(body);
            assertThatThrownBy(() -> adapter.readGroups(FROM, CUTOFF, 3, 0L, 2), body).isInstanceOf(SharedShippingAddressSourceException.class)
                .hasNoCause().hasMessageNotContaining(MARKER).hasMessageNotContaining(ORDER)
                .extracting(error -> ((SharedShippingAddressSourceException) error).reason()).isEqualTo(Reason.INVALID_RESPONSE);
        }
        // 커서와 같은 아이디(앞 쪽 마지막 묶음)가 다시 오면 거절한다.
        reply(page(false, ok));
        assertThatThrownBy(() -> adapter.readGroups(FROM, CUTOFF, 3, Long.parseLong(ORDER), 2)).isInstanceOf(SharedShippingAddressSourceException.class);
        when(client.readGroups(anyString(), anyString(), anyInt(), anyLong(), anyInt())).thenReturn(ResponseEntity.status(HttpStatus.NO_CONTENT).body(page(false)));
        assertThatThrownBy(() -> adapter.readGroups(FROM, CUTOFF, 3, 0L, 2)).isInstanceOf(SharedShippingAddressSourceException.class);
        when(client.readGroups(anyString(), anyString(), anyInt(), anyLong(), anyInt())).thenReturn(null);
        assertThatThrownBy(() -> adapter.readGroups(FROM, CUTOFF, 3, 0L, 2)).isInstanceOf(SharedShippingAddressSourceException.class);
        assertThat(output.getAll()).doesNotContain(ORDER).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @CsvSource({"401, UNAUTHENTICATED", "403, FORBIDDEN", "400, REQUEST_REJECTED", "404, REQUEST_REJECTED", "408, UNAVAILABLE", "429, UNAVAILABLE",
        "500, UNAVAILABLE", "503, UNAVAILABLE"})
    void remoteStatusesMapToFixedReasonsWithoutTheRemoteBody(int status, Reason reason, CapturedOutput output) {
        when(client.readGroups(anyString(), anyString(), anyInt(), anyLong(), anyInt())).thenThrow(feignError(status));

        assertThatThrownBy(() -> adapter.readGroups(FROM, CUTOFF, 3, 0L, 50)).isInstanceOf(SharedShippingAddressSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER)
            .extracting(error -> ((SharedShippingAddressSourceException) error).reason()).isEqualTo(reason);
        assertThat(output.getAll()).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"transport", "decode"})
    void transportAndDecodeFailuresHideTheCause(String kind) {
        RuntimeException failure = "decode".equals(kind)
            ? new DecodeException(200, MARKER + ORDER, request())
            : new IllegalStateException(MARKER + ORDER);
        when(client.readGroups(anyString(), anyString(), anyInt(), anyLong(), anyInt())).thenThrow(failure);

        assertThatThrownBy(() -> adapter.readGroups(FROM, CUTOFF, 3, 0L, 50)).isInstanceOf(SharedShippingAddressSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER).hasMessageNotContaining(ORDER)
            .extracting(error -> ((SharedShippingAddressSourceException) error).reason())
            .isEqualTo("decode".equals(kind) ? Reason.INVALID_RESPONSE : Reason.UNAVAILABLE);
    }

    @Test
    void anOpenCircuitFailsWithoutCallingOrder() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("order-shared-shipping-addresses").transitionToOpenState();
        var openAdapter = new SharedShippingAddressSourceClientAdapter(client, new SharedShippingAddressSourceInternalResponseSupport(registry));

        assertThatThrownBy(() -> openAdapter.readGroups(FROM, CUTOFF, 3, 0L, 50)).isInstanceOf(SharedShippingAddressSourceException.class).hasNoCause()
            .extracting(error -> ((SharedShippingAddressSourceException) error).reason()).isEqualTo(Reason.UNAVAILABLE);
        verify(client, never()).readGroups(anyString(), anyString(), anyInt(), anyLong(), anyInt());
    }

    @Test
    void theOtherOrderSourceCircuitsAreSeparate() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("order-unresolved-returns").transitionToOpenState();
        registry.circuitBreaker("order-repeated-cancellations").transitionToOpenState();
        registry.circuitBreaker("order-high-value-orders").transitionToOpenState();
        registry.circuitBreaker("fulfillment-evidence-order").transitionToOpenState();
        var separate = new SharedShippingAddressSourceClientAdapter(client, new SharedShippingAddressSourceInternalResponseSupport(registry));
        reply(page(false));

        assertThat(separate.readGroups(FROM, CUTOFF, 3, 0L, 50).groups()).isEmpty();
    }

    @Test
    void feignSendsTheWindowMinimumCursorAndLimitOnTheInternalPath() {
        var requests = new ArrayList<URI>();
        var feignClient = Feign.builder().contract(new SpringMvcContract())
            .client((request, options) -> {
                requests.add(URI.create(request.url()));
                return feign.Response.builder().status(200).request(request).build();
            })
            .decoder((response, type) -> ResponseEntity.ok(page(false)))
            .target(SharedShippingAddressSourceClient.class, "http://order-service");
        var transportAdapter = new SharedShippingAddressSourceClientAdapter(feignClient,
            new SharedShippingAddressSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));
        var from = Instant.parse("2026-11-17T03:00:00.000001Z");

        assertThat(transportAdapter.readGroups(from, CUTOFF, 3, 42L, 50).groups()).isEmpty();

        assertThat(requests).singleElement().satisfies(uri -> {
            assertThat(uri.getPath()).isEqualTo(PATH);
            assertThat(queryOf(uri)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "fromInclusive", "2026-11-17T03:00:00.000001Z", "cutoffExclusive", "2026-12-17T02:59:00Z", "minMembers", "3",
                "afterOrderId", "42", "limit", "50"));
        });
    }

    private void reply(String body) {
        when(client.readGroups(anyString(), anyString(), anyInt(), anyLong(), anyInt())).thenReturn(ResponseEntity.ok(body));
    }

    private static Map<String, String> queryOf(URI uri) {
        return Arrays.stream(uri.getQuery().split("&")).map(pair -> pair.split("=", 2))
            .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
    }

    private static String envelope(String body) {
        return "{\"dataHeader\":{\"success\":true,\"resultCode\":null,\"resultMessage\":null,\"fieldErrors\":null},\"dataBody\":" + body + "}";
    }

    private static String page(boolean truncated, String... rows) {
        return envelope("{\"groups\":[" + String.join(",", rows) + "],\"truncated\":" + truncated + "}");
    }

    private static String row(String representativeOrderId, long memberCount, Instant lastOrderedAt) {
        return row(representativeOrderId, Long.toString(memberCount), lastOrderedAt);
    }

    private static String row(String representativeOrderId, String countJson, Instant lastOrderedAt) {
        return "{\"representativeOrderId\":\"" + representativeOrderId + "\",\"memberCount\":" + countJson + ",\"lastOrderedAt\":\"" + lastOrderedAt + "\"}";
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://order-service" + PATH, Collections.emptyMap(), null, StandardCharsets.UTF_8, null);
    }

    private static FeignException feignError(int status) {
        var response = feign.Response.builder().status(status).reason("x").request(request())
            .body(("{\"dataHeader\":{\"success\":false,\"resultCode\":\"ORDER_086\",\"resultMessage\":\"" + MARKER + "\"}}")
                .getBytes(StandardCharsets.UTF_8))
            .headers(Map.of()).build();
        return FeignException.errorStatus("SharedShippingAddressSourceClient#readGroups", response);
    }
}
