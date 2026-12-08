package com.commercefoundry.domainlayer.settlement.adapter.out.client.pg.toss;

import static com.commercefoundry.domainlayer.settlement.adapter.out.client.pg.toss.TossSettlementGatewayAdapter.COLLECTION_DEADLINE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.domainlayer.settlement.application.exception.SettlementCollectionException;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementCollectionException.Failure;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentMethod;
import com.commercefoundry.global.properties.TossPaymentsProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import feign.FeignException;
import feign.Request;
import feign.Response;
import feign.RetryableException;
import feign.codec.ErrorDecoder;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 정산 어댑터의 429 백오프 · 실패 분류 · 응답 해석 — 가짜 클라이언트와 대기를 기록만 하는 sleeper 로 본다. HTTP 계약은 {@link TossSettlementGatewayAdapterWireMockTest}.
 * 키 · 결제키 · 거래키는 형식만 흉내 낸 합성 값이다.
 */
class TossSettlementGatewayAdapterTest {

    static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    static final String METHOD_KEY = "TossSettlementsClient#getSettlements";

    final FakeClient client = new FakeClient();
    final List<Duration> sleeps = new ArrayList<>();
    /** 시험이 앞당기는 시계 — 대기(sleeper)도 실제로 자지 않고 이 시계만 앞당긴다. */
    final MutableClock clock = new MutableClock(Instant.parse("2026-11-21T00:00:00Z"));
    final TossSettlementGatewayAdapter adapter = new TossSettlementGatewayAdapter(client,
        new TossPaymentsProperties("test_sk_dummySettlementUnit0001", "http://127.0.0.1:9"), JsonMapper.builder().build(), clock, wait -> {
            sleeps.add(wait);
            clock.advance(wait);
        });

    @Nested
    @DisplayName("429 제한 백오프")
    class RateLimit {

        @Test
        @DisplayName("Retry-After 가 없으면 1s → 2s → 4s 로 세 번까지 다시 부르고 성공하면 그 결과다")
        void exponentialBackoffThenSuccess() {
            client.enqueue(error(429, Map.of()), error(429, Map.of()), error(429, Map.of()), body("[" + item("tx-1", "tgen_unit_0001", "129000", null) + "]"));

            List<PgSettlementItem> items = adapter.fetchSettlements(SOLD_DATE);

            assertThat(items).hasSize(1);
            assertThat(sleeps).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));
            assertThat(client.calls).isEqualTo(4);
        }

        @Test
        @DisplayName("세 번 다시 불러도 429 면 RATE_LIMITED — 네 번째 대기는 없다")
        void exhausted() {
            client.enqueue(error(429, Map.of()), error(429, Map.of()), error(429, Map.of()), error(429, Map.of()));

            assertFailure(Failure.RATE_LIMITED);
            assertThat(client.calls).isEqualTo(4);
            assertThat(sleeps).hasSize(3);
        }

        @ParameterizedTest
        @CsvSource({"7, 7", "0, 0", "120, 30", "'Wed, 21 Oct 2015 07:28:00 GMT', 1", "-3, 1"})
        @DisplayName("Retry-After(초)가 있으면 그 값 · 상한 30s, 숫자가 아니면 지수 백오프")
        void retryAfterHeader(String header, long expectedSeconds) {
            client.enqueue(error(429, Map.of("Retry-After", List.of(header))), body("[]"));

            adapter.fetchSettlements(SOLD_DATE);

            assertThat(sleeps).containsExactly(Duration.ofSeconds(expectedSeconds));
        }
    }

    @Nested
    @DisplayName("재시도하지 않는 실패")
    class NoRetry {

        @Test
        @DisplayName("5xx — UNAVAILABLE, 한 번만 부른다")
        void serverError() {
            client.enqueue(error(503, Map.of()));

            assertFailure(Failure.UNAVAILABLE);
            assertThat(client.calls).isEqualTo(1);
            assertThat(sleeps).isEmpty();
        }

        @Test
        @DisplayName("타임아웃(IOException 은 status -1) — UNAVAILABLE, 한 번만 부른다")
        void timeout() {
            client.enqueue(() -> {
                throw new RetryableException(-1, "Read timed out", Request.HttpMethod.GET, new SocketTimeoutException("Read timed out"), (Long) null,
                    request());
            });

            assertFailure(Failure.UNAVAILABLE);
            assertThat(client.calls).isEqualTo(1);
            assertThat(sleeps).isEmpty();
        }

        @Test
        @DisplayName("401(키 문제) — REJECTED, 한 번만 부른다")
        void unauthorized() {
            client.enqueue(error(401, Map.of()));

            assertFailure(Failure.REJECTED);
            assertThat(client.calls).isEqualTo(1);
        }
    }

    /**
     * 수집 전체 시간 상한 10분 — 매출일 수집 리스(15분)보다 짧다. 요청을 보내기 전에만 본다(이미 보낸 요청은 read timeout 이 끊는다).
     */
    @Nested
    @DisplayName("수집 전체 시간 상한")
    class CollectionDeadline {

        @Test
        @DisplayName("첫 페이지가 10분을 넘겨 끝나면 다음 페이지를 부르지 않고 UNAVAILABLE")
        void stopsBeforeNextPage() {
            client.enqueue(slow(COLLECTION_DEADLINE.plusSeconds(1), body(fullPage())), body("[]"));

            assertFailure(Failure.UNAVAILABLE);
            assertThat(client.calls).isEqualTo(1);
        }

        @Test
        @DisplayName("429 백오프가 쌓여 10분을 넘기면 다음 재시도를 보내지 않고 UNAVAILABLE — RATE_LIMITED 가 아니다")
        void stopsBeforeRetryAfterBackoff() {
            client.enqueue(slow(COLLECTION_DEADLINE.minusSeconds(10), error(429, Map.of("Retry-After", List.of("30")))), body("[]"));

            assertFailure(Failure.UNAVAILABLE);
            assertThat(client.calls).isEqualTo(1);
            assertThat(sleeps).containsExactly(Duration.ofSeconds(30));
        }

        @Test
        @DisplayName("정확히 10분이면 아직 상한 안이다 — 넘어야(초과) 끊는다")
        void exactlyAtDeadlineContinues() {
            client.enqueue(slow(COLLECTION_DEADLINE, body(fullPage())), body("[]"));

            assertThat(adapter.fetchSettlements(SOLD_DATE)).hasSize(TossSettlementGatewayAdapter.PAGE_SIZE);
            assertThat(client.calls).isEqualTo(2);
        }

        @Test
        @DisplayName("상한은 호출마다 다시 잰다 — 앞 수집이 오래 걸렸어도 다음 수집은 새로 10분이다")
        void deadlineIsPerCollection() {
            client.enqueue(slow(COLLECTION_DEADLINE.minusSeconds(1), body("[]")), body("[]"));

            adapter.fetchSettlements(SOLD_DATE);
            adapter.fetchSettlements(SOLD_DATE);

            assertThat(client.calls).isEqualTo(2);
        }
    }

    @Nested
    @DisplayName("응답 해석")
    class Parsing {

        @Test
        @DisplayName("승인 · 취소(음수) · 취소(양수 + cancel 객체) — 취소는 언제나 음수로 정규화한다")
        void normalizesCancelSign() {
            client.enqueue(body("[" + item("tx-1", "tgen_unit_0001", "129000", null) + "," + item("tx-2", "tgen_unit_0001", "-29000", null) + ","
                + item("tx-3", "tgen_unit_0001", "1000", "{\"cancelAmount\":1000}") + "]"));

            List<PgSettlementItem> items = adapter.fetchSettlements(SOLD_DATE);

            assertThat(items).extracting(PgSettlementItem::amount).containsExactly(129_000L, -29_000L, -1_000L);
            assertThat(items).extracting(PgSettlementItem::canceled).containsExactly(false, true, true);
        }

        @Test
        @DisplayName("수수료 합 = fees 공급가 합 · 지급 금액 · 결제수단 · 승인 시각 · 지급일을 옮긴다")
        void mapsFields() {
            client.enqueue(body("[" + item("tx-1", "tgen_unit_0001", "129000", null) + "]"));

            PgSettlementItem item = adapter.fetchSettlements(SOLD_DATE).getFirst();

            assertThat(item.feeAmount()).isEqualTo(3_000);
            assertThat(item.payOutAmount()).isEqualTo(125_700);
            assertThat(item.method()).isEqualTo(SettlementPaymentMethod.CARD);
            assertThat(item.approvedAt()).isEqualTo(Instant.parse("2026-11-20T01:00:03Z"));
            assertThat(item.paidOutDate()).isEqualTo(LocalDate.parse("2026-11-23"));
            assertThat(item.pgOrderId()).isEqualTo("9000000001");
        }

        @ParameterizedTest
        @CsvSource({"12.34, 0.45, 11.80", "1.234e1, 45e-2, 118e-1"})
        @DisplayName("합성 USD 응답의 거래 · 수수료 · 지급 금액을 십진수와 지수 표기에서 각각 센트로 읽는다")
        void normalizesSyntheticUsdAmounts(String amount, String fee, String payOut) {
            enqueueSyntheticUsd(amount, fee, payOut);

            PgSettlementItem item = adapter.fetchSettlements(SOLD_DATE).getFirst();

            assertThat(item.currency()).isEqualTo(CurrencyCode.USD);
            assertThat(item.amount()).isEqualTo(1_234);
            assertThat(item.feeAmount()).isEqualTo(45);
            assertThat(item.payOutAmount()).isEqualTo(1_180);
        }

        @ParameterizedTest
        @CsvSource({
            "90071992547409.91, 90071992547409.89, 90071992547409.87, 9007199254740991, 9007199254740989, 9007199254740987",
            "92233720368547758.07, 0.00, 0.00, 9223372036854775807, 0, 0"
        })
        @DisplayName("합성 USD JSON 숫자의 센트를 거래 · 수수료 · 지급 금액 모두 정확히 보존한다")
        void preservesLargeSyntheticUsdAmounts(String amount, String fee, String payOut, long amountCents, long feeCents, long payOutCents) {
            enqueueSyntheticUsd(amount, fee, payOut);

            assertThat(adapter.fetchSettlements(SOLD_DATE)).extracting(
                PgSettlementItem::amount, PgSettlementItem::feeAmount, PgSettlementItem::payOutAmount)
                .containsExactly(tuple(amountCents, feeCents, payOutCents));
        }

        @Test
        @DisplayName("합성 USD 부분취소는 양수와 음수 표기 모두 음수 센트로 읽고 같은 결제의 두 거래를 보존한다")
        void normalizesSyntheticUsdPartialCancellations() {
            client.enqueue(body("""
                [{"transactionKey":"tx-usd-cancel-1","paymentKey":"fixture-payment-usd","currency":"USD","soldDate":"%s",
                  "amount":3.21,"fees":[{"supplyAmount":-0.04}],"payOutAmount":-3.17,"cancel":{}},
                 {"transactionKey":"tx-usd-cancel-2","paymentKey":"fixture-payment-usd","currency":"USD","soldDate":"%s",
                  "amount":-0.45,"fees":[{"supplyAmount":-0.01}],"payOutAmount":-0.44}]
                """.formatted(SOLD_DATE, SOLD_DATE)));

            List<PgSettlementItem> items = adapter.fetchSettlements(SOLD_DATE);

            assertThat(items).extracting(PgSettlementItem::transactionKey, PgSettlementItem::paymentKey, PgSettlementItem::currency,
                    PgSettlementItem::canceled, PgSettlementItem::amount, PgSettlementItem::feeAmount, PgSettlementItem::payOutAmount)
                .containsExactly(tuple("tx-usd-cancel-1", "fixture-payment-usd", CurrencyCode.USD, true, -321L, -4L, -317L),
                    tuple("tx-usd-cancel-2", "fixture-payment-usd", CurrencyCode.USD, true, -45L, -1L, -44L));
        }

        @ParameterizedTest
        @CsvSource({
            "12.345, 0.45, 11.80",
            "12.34, 0.451, 11.80",
            "12.34, 0.45, 11.801",
            "12.340000000000000001, 0.45, 11.80",
            "12.34, 0.450000000000000001, 11.80",
            "12.34, 0.45, 11.800000000000000001",
            "92233720368547758.08, 0.45, 11.80",
            "100000000000000000.00, 0.45, 11.80",
            "1e25, 0.45, 11.80",
            "1e-30, 0.45, 11.80"
        })
        @DisplayName("합성 USD 수치의 센트 미만 정밀도와 long 범위 초과를 거절한다")
        void rejectsSubCentPrecisionOrOverflowInSyntheticUsdAmounts(String amount, String fee, String payOut) {
            enqueueSyntheticUsd(amount, fee, payOut);

            assertFailure(Failure.CONTRACT_VIOLATION);
        }

        /** 기존 토스 파서의 합성 입력. 실제 PayPal 거래가 이 API에 들어오는지는 별도 계약이다. */
        private void enqueueSyntheticUsd(String amount, String fee, String payOut) {
            client.enqueue(body("""
                [{"transactionKey":"tx-synthetic-usd","paymentKey":"fixture-payment-usd","currency":"USD","soldDate":"%s",
                  "amount":%s,"fees":[{"supplyAmount":%s}],"payOutAmount":%s}]
                """.formatted(SOLD_DATE, amount, fee, payOut)));
        }

        @Test
        @DisplayName("같은 거래키가 같은 내용으로 두 번 오면 하나로 합친다")
        void mergesIdenticalDuplicates() {
            String same = item("tx-1", "tgen_unit_0001", "129000", null);
            client.enqueue(body("[" + same + "," + same + "]"));

            assertThat(adapter.fetchSettlements(SOLD_DATE)).hasSize(1);
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
            "{\"data\":[]}",
            "not-json",
            "[{\"transactionKey\":\"tx-1\",\"currency\":\"KRW\",\"amount\":1,\"soldDate\":\"2026-11-20\"}]",
            "[{\"transactionKey\":\"tx-1\",\"paymentKey\":\"tgen_unit_0001\",\"currency\":\"KRW\",\"amount\":100.5,\"soldDate\":\"2026-11-20\"}]",
            "[{\"transactionKey\":\"tx-1\",\"paymentKey\":\"tgen_unit_0001\",\"currency\":\"KRW\",\"amount\":1,\"soldDate\":\"2026-11-21\"}]",
            "[{\"transactionKey\":\"tx-1\",\"paymentKey\":\"tgen_unit_0001\",\"currency\":\"JPY\",\"amount\":1,\"soldDate\":\"2026-11-20\"}]",
            "[{\"transactionKey\":\"tx-1\",\"paymentKey\":\"tgen_unit_0001\",\"currency\":\"KRW\",\"amount\":1,\"soldDate\":\"2026-11-20\"},"
                + "{\"transactionKey\":\"tx-1\",\"paymentKey\":\"tgen_unit_0001\",\"currency\":\"KRW\",\"amount\":2,\"soldDate\":\"2026-11-20\"}]"
        })
        @DisplayName("래퍼 객체 · 깨진 JSON · 필수 칸 없음 · 통화 자릿수 초과 · 다른 매출일 · 모르는 통화 · 다른 내용의 같은 거래키는 계약 위반")
        void contractViolations(String json) {
            client.enqueue(body(json));

            assertFailure(Failure.CONTRACT_VIOLATION);
        }
    }

    private void assertFailure(Failure failure) {
        assertThatThrownBy(() -> adapter.fetchSettlements(SOLD_DATE)).isInstanceOfSatisfying(SettlementCollectionException.class,
            exception -> assertThat(exception.getFailure()).isEqualTo(failure));
    }

    /** 토스 Settlement 항목을 흉내 낸 합성 JSON. 읽지 않는 칸(mId · interestFee · vat)도 섞어 모르는 칸을 무시하는지 같이 본다. */
    static String item(String transactionKey, String paymentKey, String amount, String cancel) {
        return """
            {"mId":"tosspayments","paymentKey":"%s","transactionKey":"%s","orderId":"9000000001","currency":"KRW","method":"카드","amount":%s,
             "interestFee":0,"fees":[{"type":"BASE","supplyAmount":2700},{"type":"INSTALLMENT_DISCOUNT","supplyAmount":300}],"supplyAmount":117273,
             "vat":11727,"payOutAmount":125700,"approvedAt":"2026-11-20T10:00:03+09:00","soldDate":"2026-11-20","paidOutDate":"2026-11-23","cancel":%s}"""
            .formatted(paymentKey, transactionKey, amount, cancel == null ? "null" : cancel);
    }

    static Supplier<byte[]> body(String json) {
        return () -> json.getBytes(StandardCharsets.UTF_8);
    }

    /** 요청이 {@code elapsed} 만큼 걸렸다고 시계를 앞당긴 뒤 {@code next} 를 낸다. */
    Supplier<byte[]> slow(Duration elapsed, Supplier<byte[]> next) {
        return () -> {
            clock.advance(elapsed);
            return next.get();
        };
    }

    /** 정확히 한 페이지(PAGE_SIZE 건) — 서로 다른 거래키라 합쳐지지 않고, 마지막 페이지가 아니라 다음 페이지를 부른다. */
    static String fullPage() {
        List<String> items = new ArrayList<>();
        for (int index = 0; index < TossSettlementGatewayAdapter.PAGE_SIZE; index++) {
            items.add(item("tx-" + index, "tgen_unit_0001", "1000", null));
        }
        return "[" + String.join(",", items) + "]";
    }

    /** Feign 기본 ErrorDecoder 가 만드는 예외 그대로 — Retry-After 가 있으면 원인을 품은 RetryableException 이다. */
    static Supplier<byte[]> error(int status, Map<String, Collection<String>> headers) {
        return () -> {
            Response response = Response.builder().status(status).reason("synthetic").request(request()).headers(headers).body(new byte[0]).build();
            Exception decoded = new ErrorDecoder.Default().decode(METHOD_KEY, response);
            throw (FeignException) decoded;
        };
    }

    static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://127.0.0.1:9/v1/settlements", Map.of(), null, StandardCharsets.UTF_8, null);
    }

    /** 앞으로만 가는 시계. */
    static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    static final class FakeClient implements TossSettlementsClient {

        final Deque<Supplier<byte[]>> outcomes = new ArrayDeque<>();
        int calls;

        @SafeVarargs
        final void enqueue(Supplier<byte[]>... next) {
            outcomes.addAll(List.of(next));
        }

        @Override
        public byte[] getSettlements(String authorization, LocalDate startDate, LocalDate endDate, String dateType, int page, int size) {
            calls++;
            assertThat(authorization).startsWith("Basic ");
            assertThat(startDate).isEqualTo(SOLD_DATE);
            assertThat(endDate).isEqualTo(SOLD_DATE);
            assertThat(dateType).isEqualTo("soldDate");
            assertThat(size).isEqualTo(TossSettlementGatewayAdapter.PAGE_SIZE);
            Supplier<byte[]> outcome = outcomes.poll();
            assertThat(outcome).as("준비하지 않은 호출 page=%d", page).isNotNull();
            return outcome.get();
        }
    }
}
