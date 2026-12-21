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

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.RepeatedCancellationSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.RepeatedCancellationSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.RepeatedCancellationSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.RepeatedCancellationSourceException.Reason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMember;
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
 * order 반복 취소 회원 원천 (#224 P3-2) — 경로 · 질의 전달, 응답 계약 검증(실패는 원격 본문 · 회원 아이디 없이 닫힘 — 중복 · 정렬 · 커서 · 하한 · 창 · 정밀도 위반),
 * 상태 코드별 고정 사유, 서킷 열림 · 분리, 로그에 회원 아이디가 없음.
 */
@ExtendWith(OutputCaptureExtension.class)
class RepeatedCancellationSourceClientAdapterTest {

    private static final String PATH = "/internal/v1/claims/repeated-cancellation-members";
    private static final Instant FROM = Instant.parse("2026-11-17T03:00:00Z");
    private static final Instant CUTOFF = Instant.parse("2026-12-17T02:59:00Z");
    private static final Instant AT = Instant.parse("2026-12-10T01:02:03.123456Z");
    /** 회원 아이디 — 예외 · 로그에 없는지 찾는다. */
    private static final String MEMBER = "9007199254740993";
    private static final String NEXT_MEMBER = "9007199254740994";
    private static final String MARKER = "synthetic-remote-body";

    private final RepeatedCancellationSourceClient client = mock(RepeatedCancellationSourceClient.class);
    private final RepeatedCancellationSourceClientAdapter adapter = new RepeatedCancellationSourceClientAdapter(client,
        new RepeatedCancellationSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

    @Test
    void readsMembersInKeysetOrder() {
        reply(page(false, row(MEMBER, 3, AT), row(NEXT_MEMBER, 12, AT.minusSeconds(60))));

        var page = adapter.readMembers(FROM, CUTOFF, 3, 0L, 50);

        assertThat(page.truncated()).isFalse();
        assertThat(page.members()).containsExactly(new RepeatedCancellationMember(Long.parseLong(MEMBER), 3, AT),
            new RepeatedCancellationMember(Long.parseLong(NEXT_MEMBER), 12, AT.minusSeconds(60)));
        verify(client).readMembers(FROM.toString(), CUTOFF.toString(), 3, 0L, 50);
    }

    @ParameterizedTest
    @ValueSource(longs = {Integer.MAX_VALUE + 1L, 9_007_199_254_740_993L, Long.MAX_VALUE})
    void readsLongCancellationCountsExactly(long canceledOrderCount) {
        reply(page(false, row(NEXT_MEMBER, canceledOrderCount, AT)));

        var page = adapter.readMembers(FROM, CUTOFF, 3, 0L, 50);

        assertThat(page.members()).singleElement().satisfies(member -> assertThat(member.canceledOrderCount()).isEqualTo(canceledOrderCount));
    }

    @Test
    void anEmptyPageAFullTruncatedPageAndTheEdgesOfTheWindowAreValid() {
        reply(page(false));
        assertThat(adapter.readMembers(FROM, CUTOFF, 3, 0L, 50).members()).isEmpty();

        reply(page(true, row(MEMBER, 3, FROM), row(NEXT_MEMBER, 4, CUTOFF.minusNanos(1_000))));
        var truncated = adapter.readMembers(FROM, CUTOFF, 3, Long.parseLong(MEMBER) - 1, 2);
        assertThat(truncated.truncated()).isTrue();
        assertThat(truncated.members()).hasSize(2);
    }

    @Test
    void unknownFieldsAreIgnored() {
        reply(envelope("{\"members\":[{\"memberId\":\"" + MEMBER + "\",\"canceledOrderCount\":3,\"lastRequestedAt\":\"" + AT
            + "\",\"note\":\"x\"}],\"truncated\":false,\"extra\":1}"));

        assertThat(adapter.readMembers(FROM, CUTOFF, 3, 0L, 50).members()).containsExactly(new RepeatedCancellationMember(Long.parseLong(MEMBER), 3, AT));
    }

    @Test
    void contractViolationsFailClosedWithoutTheRemoteBodyOrTheMemberId(CapturedOutput output) {
        var ok = row(MEMBER, 3, AT);
        var oversized = IntStream.rangeClosed(1, 3).mapToObj(index -> row(Long.toString(index), 3, AT)).toArray(String[]::new);
        var bodies = new ArrayList<String>(List.of(
            "", "null", "[]", "{\"dataHeader\":{\"success\":true}}", page(false, ok) + " {}",
            "{\"dataHeader\":{\"success\":false,\"resultCode\":\"ORDER_083\",\"resultMessage\":\"" + MARKER + "\",\"fieldErrors\":null},\"dataBody\":null}",
            envelope("{\"members\":[],\"truncated\":\"false\"}"), envelope("{\"members\":null,\"truncated\":false}"),
            envelope("{\"members\":[],\"truncated\":false,\"truncated\":true}"),
            // 잘렸는데 상한보다 적음 · 상한보다 많음
            page(true, ok), page(false, oversized),
            // 아이디 형식
            page(false, row("0", 3, AT)), page(false, row("0" + MEMBER, 3, AT)), page(false, row("-3", 3, AT)), page(false, row(MEMBER + "x", 3, AT)),
            envelope("{\"members\":[{\"memberId\":" + MEMBER + ",\"canceledOrderCount\":3,\"lastRequestedAt\":\"" + AT + "\"}],\"truncated\":false}"),
            // 중복 · 내림차순 · 커서 이하
            page(false, ok, ok), page(false, row(NEXT_MEMBER, 3, AT), row(MEMBER, 3, AT)),
            // 하한 미만 · 정수 아님 · 문자열 · long 범위 초과 · 빠짐
            page(false, row(MEMBER, 2, AT)), page(false, row(MEMBER, -3, AT)),
            page(false, row(MEMBER, "3.0", AT)), page(false, row(MEMBER, "3.5", AT)), page(false, row(MEMBER, "true", AT)),
            page(false, row(MEMBER, "\"3\"", AT)), page(false, row(MEMBER, "9223372036854775808", AT)),
            // 2^64 + 3을 범위 확인 없이 long으로 변환하면 하한인 3이 된다.
            page(false, row(MEMBER, "18446744073709551619", AT)),
            envelope("{\"members\":[{\"memberId\":\"" + MEMBER + "\",\"lastRequestedAt\":\"" + AT + "\"}],\"truncated\":false}"),
            // 시각: 창 밖 · 나노초 · 빠짐
            page(false, row(MEMBER, 3, FROM.minusNanos(1_000))), page(false, row(MEMBER, 3, CUTOFF)), page(false, row(MEMBER, 3, AT.plusNanos(1))),
            envelope("{\"members\":[{\"memberId\":\"" + MEMBER + "\",\"canceledOrderCount\":3}],\"truncated\":false}")));
        for (var body : bodies) {
            reply(body);
            assertThatThrownBy(() -> adapter.readMembers(FROM, CUTOFF, 3, 0L, 2), body).isInstanceOf(RepeatedCancellationSourceException.class)
                .hasNoCause().hasMessageNotContaining(MARKER).hasMessageNotContaining(MEMBER)
                .extracting(error -> ((RepeatedCancellationSourceException) error).reason()).isEqualTo(Reason.INVALID_RESPONSE);
        }
        // 커서와 같은 아이디(앞 쪽 마지막 회원)가 다시 오면 거절한다.
        reply(page(false, ok));
        assertThatThrownBy(() -> adapter.readMembers(FROM, CUTOFF, 3, Long.parseLong(MEMBER), 2)).isInstanceOf(RepeatedCancellationSourceException.class);
        when(client.readMembers(anyString(), anyString(), anyInt(), anyLong(), anyInt())).thenReturn(ResponseEntity.status(HttpStatus.NO_CONTENT).body(page(false)));
        assertThatThrownBy(() -> adapter.readMembers(FROM, CUTOFF, 3, 0L, 2)).isInstanceOf(RepeatedCancellationSourceException.class);
        when(client.readMembers(anyString(), anyString(), anyInt(), anyLong(), anyInt())).thenReturn(null);
        assertThatThrownBy(() -> adapter.readMembers(FROM, CUTOFF, 3, 0L, 2)).isInstanceOf(RepeatedCancellationSourceException.class);
        assertThat(output.getAll()).doesNotContain(MEMBER).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @CsvSource({"401, UNAUTHENTICATED", "403, FORBIDDEN", "400, REQUEST_REJECTED", "404, REQUEST_REJECTED", "408, UNAVAILABLE", "429, UNAVAILABLE",
        "500, UNAVAILABLE", "503, UNAVAILABLE"})
    void remoteStatusesMapToFixedReasonsWithoutTheRemoteBody(int status, Reason reason, CapturedOutput output) {
        when(client.readMembers(anyString(), anyString(), anyInt(), anyLong(), anyInt())).thenThrow(feignError(status));

        assertThatThrownBy(() -> adapter.readMembers(FROM, CUTOFF, 3, 0L, 50)).isInstanceOf(RepeatedCancellationSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER)
            .extracting(error -> ((RepeatedCancellationSourceException) error).reason()).isEqualTo(reason);
        assertThat(output.getAll()).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"transport", "decode"})
    void transportAndDecodeFailuresHideTheCause(String kind) {
        RuntimeException failure = "decode".equals(kind)
            ? new DecodeException(200, MARKER + MEMBER, request())
            : new IllegalStateException(MARKER + MEMBER);
        when(client.readMembers(anyString(), anyString(), anyInt(), anyLong(), anyInt())).thenThrow(failure);

        assertThatThrownBy(() -> adapter.readMembers(FROM, CUTOFF, 3, 0L, 50)).isInstanceOf(RepeatedCancellationSourceException.class)
            .hasNoCause().hasMessageNotContaining(MARKER).hasMessageNotContaining(MEMBER)
            .extracting(error -> ((RepeatedCancellationSourceException) error).reason())
            .isEqualTo("decode".equals(kind) ? Reason.INVALID_RESPONSE : Reason.UNAVAILABLE);
    }

    @Test
    void anOpenCircuitFailsWithoutCallingOrder() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("order-repeated-cancellations").transitionToOpenState();
        var openAdapter = new RepeatedCancellationSourceClientAdapter(client, new RepeatedCancellationSourceInternalResponseSupport(registry));

        assertThatThrownBy(() -> openAdapter.readMembers(FROM, CUTOFF, 3, 0L, 50)).isInstanceOf(RepeatedCancellationSourceException.class).hasNoCause()
            .extracting(error -> ((RepeatedCancellationSourceException) error).reason()).isEqualTo(Reason.UNAVAILABLE);
        verify(client, never()).readMembers(anyString(), anyString(), anyInt(), anyLong(), anyInt());
    }

    @Test
    void theOtherOrderSourceCircuitsAreSeparate() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("order-unresolved-returns").transitionToOpenState();
        registry.circuitBreaker("fulfillment-evidence-order").transitionToOpenState();
        var separate = new RepeatedCancellationSourceClientAdapter(client, new RepeatedCancellationSourceInternalResponseSupport(registry));
        reply(page(false));

        assertThat(separate.readMembers(FROM, CUTOFF, 3, 0L, 50).members()).isEmpty();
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
            .target(RepeatedCancellationSourceClient.class, "http://order-service");
        var transportAdapter = new RepeatedCancellationSourceClientAdapter(feignClient,
            new RepeatedCancellationSourceInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));
        var from = Instant.parse("2026-11-17T03:00:00.000001Z");

        assertThat(transportAdapter.readMembers(from, CUTOFF, 3, 42L, 50).members()).isEmpty();

        assertThat(requests).singleElement().satisfies(uri -> {
            assertThat(uri.getPath()).isEqualTo(PATH);
            assertThat(queryOf(uri)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "fromInclusive", "2026-11-17T03:00:00.000001Z", "cutoffExclusive", "2026-12-17T02:59:00Z", "minOrders", "3",
                "afterMemberId", "42", "limit", "50"));
        });
    }

    private void reply(String body) {
        when(client.readMembers(anyString(), anyString(), anyInt(), anyLong(), anyInt())).thenReturn(ResponseEntity.ok(body));
    }

    private static Map<String, String> queryOf(URI uri) {
        return Arrays.stream(uri.getQuery().split("&")).map(pair -> pair.split("=", 2))
            .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
    }

    private static String envelope(String body) {
        return "{\"dataHeader\":{\"success\":true,\"resultCode\":null,\"resultMessage\":null,\"fieldErrors\":null},\"dataBody\":" + body + "}";
    }

    private static String page(boolean truncated, String... rows) {
        return envelope("{\"members\":[" + String.join(",", rows) + "],\"truncated\":" + truncated + "}");
    }

    private static String row(String memberId, long canceledOrderCount, Instant lastRequestedAt) {
        return row(memberId, Long.toString(canceledOrderCount), lastRequestedAt);
    }

    private static String row(String memberId, String countJson, Instant lastRequestedAt) {
        return "{\"memberId\":\"" + memberId + "\",\"canceledOrderCount\":" + countJson + ",\"lastRequestedAt\":\"" + lastRequestedAt + "\"}";
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://order-service" + PATH, Collections.emptyMap(), null, StandardCharsets.UTF_8, null);
    }

    private static FeignException feignError(int status) {
        var response = feign.Response.builder().status(status).reason("x").request(request())
            .body(("{\"dataHeader\":{\"success\":false,\"resultCode\":\"ORDER_082\",\"resultMessage\":\"" + MARKER + "\"}}")
                .getBytes(StandardCharsets.UTF_8))
            .headers(Map.of()).build();
        return FeignException.errorStatus("RepeatedCancellationSourceClient#readMembers", response);
    }
}
