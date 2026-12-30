package com.commercefoundry.domainlayer.contributionmargin.application.model;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortComparison.Rejection;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.Line;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RecordedRefund;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RefundItem;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RestockState;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Decision;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Observation;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.RecordedResult;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Status;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort.Reference;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort.Approval;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort.Cohort;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

class ContributionMarginCohortEvidenceTest {

    private static final long JOB_ID = 9_007_199_254_740_993L;
    private static final Instant FROM = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-02T00:00:00Z");
    private static final Instant AT = Instant.parse("2026-12-01T12:00:00.123456Z");
    private static final Instant READ_AT = Instant.parse("2026-12-02T00:00:01.234567Z");
    private static final Query ALL = new Query(FROM, TO, null);

    /** 손으로 고정한 v1 본문이다. 쓰기 코드의 출력으로 갱신하면 형식 변경을 놓치므로 그대로 둔다. */
    private static final String STORED_V1 = """
        {
          "version": 1, "jobId": "9007199254740993",
          "from": "2026-12-01T00:00:00Z", "to": "2026-12-02T00:00:00Z", "currency": null,
          "orderReadStartedAt": "2026-12-02T00:00:01.234567Z",
          "approvals": [
            {"orderId": "1", "paymentId": "1001", "approvedAt": "2026-12-01T12:00:00.123456Z", "currency": "KRW", "orderPaymentId": "5001"},
            {"orderId": "2", "paymentId": "1002", "approvedAt": "2026-12-01T12:00:00.123456Z", "currency": "USD", "orderPaymentId": "5002"}
          ],
          "orders": [
            {
              "orderId": "1", "paymentId": "1001", "approvedAt": "2026-12-01T12:00:00.123456Z", "currency": "KRW",
              "itemsAmount": {"amount": 500, "currency": "KRW"}, "shippingFee": {"amount": 30, "currency": "KRW"},
              "totalAmount": {"amount": 530, "currency": "KRW"},
              "lines": [
                {"lineId": "1", "productId": "21", "skuId": "11", "quantity": 3,
                  "unitPrice": {"amount": 100, "currency": "KRW"}, "lineAmount": {"amount": 300, "currency": "KRW"}},
                {"lineId": "2", "productId": "22", "skuId": null, "quantity": 1,
                  "unitPrice": {"amount": 200, "currency": "KRW"}, "lineAmount": {"amount": 200, "currency": "KRW"}}
              ],
              "refunds": [
                {"claimId": "50", "kind": "CANCELLATION", "restockState": "NOT_APPLICABLE",
                  "recordedRefund": {"amount": 100, "currency": "KRW"}, "returnDeduction": null,
                  "lines": [{"lineId": "1", "quantity": 1, "restockedQuantity": null}]},
                {"claimId": "51", "kind": "RETURN", "restockState": "NOT_REQUESTED",
                  "recordedRefund": {"amount": 90, "currency": "KRW"}, "returnDeduction": {"amount": 10, "currency": "KRW"},
                  "lines": [{"lineId": "1", "quantity": 1, "restockedQuantity": 0}]},
                {"claimId": "52", "kind": "RETURN", "restockState": "UNKNOWN",
                  "recordedRefund": {"amount": 200, "currency": "KRW"}, "returnDeduction": {"amount": 0, "currency": "KRW"},
                  "lines": [{"lineId": "2", "quantity": 1, "restockedQuantity": null}]}
              ]
            },
            {
              "orderId": "2", "paymentId": "1002", "approvedAt": "2026-12-01T12:00:00.123456Z", "currency": "USD",
              "itemsAmount": {"amount": 100, "currency": "USD"}, "shippingFee": {"amount": 0, "currency": "USD"},
              "totalAmount": {"amount": 100, "currency": "USD"},
              "lines": [
                {"lineId": "2001", "productId": "21", "skuId": "11", "quantity": 1,
                  "unitPrice": {"amount": 100, "currency": "USD"}, "lineAmount": {"amount": 100, "currency": "USD"}}
              ],
              "refunds": []
            }
          ]
        }
        """;

    @Test
    @DisplayName("전체 통화의 라인·환불·미확인 복원 자료를 손실 없이 되읽는다")
    void roundTripsEveryOrderFactAcrossCurrencies() {
        var orders = List.of(refundedOrder(), order(2, USD, 1));
        // 주문 서비스 시계의 나노초는 칸과 본문에서 같은 마이크로초로 맞춘다.
        var evidence = ContributionMarginCohortEvidence.capture(JOB_ID, 2, ALL, complete(ALL, READ_AT.plusNanos(89), orders));

        var cohort = evidence.toCohort(JOB_ID, ALL);

        assertThat(cohort.query()).isEqualTo(ALL);
        assertThat(cohort.orders()).isEqualTo(orders);
        assertThat(cohort.includedApprovals()).isEqualTo(Set.of(new Approval(1, 1001, AT, KRW), new Approval(2, 1002, AT, USD)));
        assertThat(evidence.orderReadStartedAt()).isEqualTo(READ_AT);
        assertThat(evidence.approvalCount()).isEqualTo(2);
        assertThat(evidence.pinnedAttempt()).isEqualTo(2);
        assertThat(evidence.bodyBytes()).isEqualTo(evidence.bodyJson().getBytes(StandardCharsets.UTF_8).length);
    }

    @Test
    @DisplayName("본문의 식별자는 문자열이며 형식 v1에 정한 필드만 담는다")
    void writesOnlyTheDocumentedFields() {
        var body = JsonMapper.builder().build().readTree(evidence().bodyJson());

        assertThat(body.propertyNames()).containsExactly("version", "jobId", "from", "to", "currency", "orderReadStartedAt", "approvals", "orders");
        assertThat(body.path("jobId").stringValue()).isEqualTo(Long.toString(JOB_ID));
        assertThat(body.path("approvals").get(0).toString())
            .isEqualTo("{\"orderId\":\"1\",\"paymentId\":\"1001\",\"approvedAt\":\"" + AT + "\",\"currency\":\"KRW\",\"orderPaymentId\":\"5001\"}");
        var order = body.path("orders").get(0);
        assertThat(order.propertyNames()).containsExactly("orderId", "paymentId", "approvedAt", "currency", "itemsAmount", "shippingFee", "totalAmount",
            "lines", "refunds");
        assertThat(order.path("lines").get(0).propertyNames())
            .containsExactly("lineId", "productId", "skuId", "quantity", "unitPrice", "lineAmount");
        assertThat(order.path("refunds").get(0).propertyNames())
            .containsExactly("claimId", "kind", "restockState", "recordedRefund", "returnDeduction", "lines");
    }

    @Test
    @DisplayName("양쪽 0건도 확인된 빈 증거로 고정한다")
    void roundTripsAnEmptyCohort() {
        var query = new Query(FROM, TO, USD);
        var evidence = ContributionMarginCohortEvidence.capture(JOB_ID, 1, query, complete(query, TO, List.of()));

        assertThat(evidence.approvalCount()).isZero();
        assertThat(evidence.toCohort(JOB_ID, query).orders()).isEmpty();
        assertThat(evidence.toCohort(JOB_ID, query).includedApprovals()).isEmpty();
    }

    @Test
    @DisplayName("보류된 대조나 다른 조건의 관측은 고정하지 않는다")
    void refusesToCaptureAnythingButTheCompletedRequest() {
        var observation = observation(ALL, READ_AT, List.of(refundedOrder()));
        for (var rejection : Rejection.values()) {
            var held = new ContributionMarginCohortComparison(observation, Set.of(rejection));
            assertFailure(() -> ContributionMarginCohortEvidence.capture(JOB_ID, 1, ALL, held), Kind.REJECTED);
        }
        var krw = new Query(FROM, TO, KRW);
        assertFailure(() -> ContributionMarginCohortEvidence.capture(JOB_ID, 1, krw, completed(observation)), Kind.REJECTED);
    }

    @ParameterizedTest(name = "{0}, 반영 행 {1}")
    @MethodSource("unappliedDecisions")
    @DisplayName("완결로 표시됐더라도 주문 반영이 확인되지 않은 승인이 있으면 고정하지 않는다")
    void refusesToCaptureAnUnappliedDecision(Status status, Long orderPaymentId) {
        var order = refundedOrder();
        var decision = new Decision(new Reference(order.orderId(), order.paymentId(), order.approvedAt(), order.currency()), status, orderPaymentId,
            RecordedResult.PAID, false, null);
        var comparison = completed(new Observation(ALL, READ_AT, List.of(order), List.of(decision)));

        assertFailure(() -> ContributionMarginCohortEvidence.capture(JOB_ID, 1, ALL, comparison), Kind.REJECTED);
    }

    private static Stream<Arguments> unappliedDecisions() {
        return Stream.of(Arguments.of(Status.REJECTION_RECORDED, 5001L), Arguments.of(Status.APPLIED, null));
    }

    @Test
    @DisplayName("기간이 끝나기 전에 시작한 관측은 고정하지도 되읽지도 않는다")
    void rejectsObservationsStartedBeforeThePeriodEnded() {
        var early = TO.minusNanos(1_000);
        assertFailure(() -> ContributionMarginCohortEvidence.capture(JOB_ID, 1, ALL, complete(ALL, early, List.of(refundedOrder()))), Kind.REJECTED);

        var evidence = evidence();
        var body = evidence.bodyJson().replace(READ_AT.toString(), early.toString());
        var fixedEarly = with(resealed(evidence, body), "orderReadStartedAt", early);
        assertFailure(() -> fixedEarly.toCohort(JOB_ID, ALL), Kind.REJECTED);
    }

    @Test
    @DisplayName("되읽었을 때 값이 달라질 자료는 고정하지 않는다")
    void refusesFactsTheBodyFormatCannotRepresent() {
        var overflowing = new ContributionMarginOrderFacts(1, 1001, AT, KRW, Money.zero(KRW), Money.zero(KRW), Money.zero(KRW),
            List.of(new Line(new SaleLine(1, 21, 11L, Money.zero(KRW), Integer.MAX_VALUE + 1L), Money.zero(KRW))), List.of());

        assertFailure(() -> ContributionMarginCohortEvidence.capture(JOB_ID, 1, ALL, complete(ALL, READ_AT, List.of(overflowing))), Kind.REJECTED);
    }

    @Test
    @DisplayName("승인 1,000건은 주문 관측의 라인 예산 15,000까지 4MiB 안에 들어간다")
    void holdsTheApprovalLimitWithinTheBodyLimit() {
        for (int lines : new int[]{1, 2, 15}) {
            var evidence = ContributionMarginCohortEvidence.capture(JOB_ID, 1, ALL,
                complete(ALL, READ_AT, LongStream.rangeClosed(1, 1000).mapToObj(n -> wideOrder(n, lines)).toList()));

            assertThat(evidence.bodyBytes()).isLessThanOrEqualTo(ContributionMarginCohortEvidence.MAX_BODY_BYTES);
            System.out.println("#362 증거 본문 approvals=1000 linesPerOrder=" + lines + " bytes=" + evidence.bodyBytes());
        }
    }

    @Test
    @DisplayName("4MiB를 넘는 본문은 잘라 저장하지 않고 상한 초과로 거절한다")
    void refusesBodiesBeyondTheLimit() {
        var orders = LongStream.rangeClosed(1, 1000).mapToObj(id -> order(id, KRW, 40)).toList();

        assertFailure(() -> ContributionMarginCohortEvidence.capture(JOB_ID, 1, ALL, complete(ALL, READ_AT, orders)), Kind.OUT_OF_BOUNDS);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("changedMarkers")
    @DisplayName("표식과 본문·요청이 하나라도 어긋나면 거절한다")
    void rejectsAChangedMarker(String component, Object value) {
        assertFailure(() -> with(evidence(), component, value).toCohort(JOB_ID, ALL), Kind.REJECTED);
    }

    private static Stream<Arguments> changedMarkers() {
        return Stream.of(
            Arguments.of("bodyJson", null),
            Arguments.of("bodyJson", evidence().bodyJson().replace("\"amount\":100,", "\"amount\":101,")),
            Arguments.of("bodySha256", "0".repeat(64)),
            Arguments.of("bodyBytes", evidence().bodyBytes() + 1),
            Arguments.of("jobId", JOB_ID + 1),
            Arguments.of("jobType", "SALES_REPORT"),
            Arguments.of("from", FROM.plusSeconds(1)),
            Arguments.of("to", TO.minusSeconds(1)),
            Arguments.of("currency", KRW),
            Arguments.of("requestVersion", 2),
            Arguments.of("formatVersion", 2),
            Arguments.of("approvalCount", 0),
            Arguments.of("orderReadStartedAt", READ_AT.plusSeconds(1))
        );
    }

    @Test
    @DisplayName("다른 작업, 기간이나 통화의 요청에는 증거를 내주지 않는다")
    void rejectsAnotherRequest() {
        var evidence = evidence();

        assertFailure(() -> evidence.toCohort(JOB_ID + 1, ALL), Kind.REJECTED);
        assertFailure(() -> evidence.toCohort(JOB_ID, new Query(FROM.minusSeconds(1), TO, null)), Kind.REJECTED);
        assertFailure(() -> evidence.toCohort(JOB_ID, new Query(FROM, TO.plusSeconds(1), null)), Kind.REJECTED);
        assertFailure(() -> evidence.toCohort(JOB_ID, new Query(FROM, TO, KRW)), Kind.REJECTED);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("contradictoryBodies")
    @DisplayName("해시가 맞더라도 본문의 연결 정보나 승인·주문 집합이 표식과 다르면 거절한다")
    void rejectsAContradictoryBodyEvenWhenItsHashMatches(String original, String replacement) {
        var evidence = evidence();
        assertThat(evidence.bodyJson()).contains(original);

        assertFailure(() -> resealed(evidence, evidence.bodyJson().replaceFirst(Pattern.quote(original), replacement))
            .toCohort(JOB_ID, ALL), Kind.REJECTED);
    }

    private static Stream<Arguments> contradictoryBodies() {
        return Stream.of(
            Arguments.of("\"version\":1", "\"version\":2"),
            Arguments.of("\"jobId\":\"" + JOB_ID + "\"", "\"jobId\":\"1\""),
            Arguments.of("\"from\":\"" + FROM + "\"", "\"from\":\"" + FROM.plusSeconds(1) + "\""),
            Arguments.of("\"to\":\"" + TO + "\"", "\"to\":\"" + TO.plusSeconds(1) + "\""),
            Arguments.of("\"currency\":null", "\"currency\":\"KRW\""),
            Arguments.of("\"currency\":null,", ""),
            Arguments.of("\"orderReadStartedAt\":\"" + READ_AT + "\"", "\"orderReadStartedAt\":\"" + TO + "\""),
            // 첫 등장은 approvals의 참조이므로 주문 집합과 어긋난다.
            Arguments.of("\"orderId\":\"1\"", "\"orderId\":\"7\""),
            Arguments.of("\"paymentId\":\"1001\"", "\"paymentId\":\"1007\""),
            Arguments.of("\"approvedAt\":\"" + AT + "\"", "\"approvedAt\":\"" + FROM + "\""),
            Arguments.of("\"orders\":[", "\"orders\":[],\"unused\":["),
            // 주문 집합은 승인과 같지만 같은 주문이 두 번 들어 매출이 두 배로 계산된다.
            Arguments.of(ordersOf(evidence()), ordersOf(evidence()) + "," + ordersOf(evidence())),
            Arguments.of("{\"version\"", "{{\"version\"")
        );
    }

    private static String ordersOf(ContributionMarginCohortEvidence evidence) {
        String body = evidence.bodyJson();
        return body.substring(body.indexOf("\"orders\":[") + "\"orders\":[".length(), body.length() - "]}".length());
    }

    @Test
    @DisplayName("이미 저장된 v1 본문은 코드가 바뀌어도 같은 코호트로 되읽는다")
    void readsTheStoredVersionOneBody() {
        var stored = resealed(new ContributionMarginCohortEvidence(JOB_ID, "CONTRIBUTION_MARGIN_REPORT", FROM, TO, null, 1, 1, 2, READ_AT, 1,
            0, null, null), STORED_V1);

        assertThat(stored.toCohort(JOB_ID, ALL)).isEqualTo(new Cohort(ALL, Set.of(new Approval(1, 1001, AT, KRW), new Approval(2, 1002, AT, USD)),
            List.of(refundedOrder(), order(2, USD, 1))));
    }

    @Test
    @DisplayName("대조 결과의 문자열 표현은 건수와 보류 사유만 담는다")
    void hidesIdentifiersFromTheComparisonStringForm() {
        var comparison = new ContributionMarginCohortComparison(observation(ALL, READ_AT, List.of(refundedOrder())), Set.of(Rejection.APPROVALS_MISMATCH));

        assertThat(comparison)
            .hasToString("ContributionMarginCohortComparison[paidOrders=1, expectedDecisions=1, rejections=[APPROVALS_MISMATCH]]");
    }

    @Test
    @DisplayName("문자열 표현에 본문과 해시를 싣지 않는다")
    void hidesTheBodyFromItsStringForm() {
        var evidence = evidence();

        assertThat(evidence.toString()).contains(Long.toString(JOB_ID), "bodyPresent=true")
            .doesNotContain("orders", "1001", evidence.bodyJson(), evidence.bodySha256());
        assertThat(with(evidence, "bodyJson", null)).hasToString(evidence.toString().replace("bodyPresent=true", "bodyPresent=false"));
    }

    private static ContributionMarginCohortEvidence evidence() {
        return ContributionMarginCohortEvidence.capture(JOB_ID, 1, ALL, complete(ALL, READ_AT, List.of(refundedOrder())));
    }

    private static ContributionMarginCohortComparison complete(Query query, Instant readAt, List<ContributionMarginOrderFacts> orders) {
        return completed(observation(query, readAt, orders));
    }

    private static ContributionMarginCohortComparison completed(Observation observation) {
        return new ContributionMarginCohortComparison(observation, Set.of());
    }

    private static Observation observation(Query query, Instant readAt, List<ContributionMarginOrderFacts> orders) {
        return new Observation(query, readAt, orders, orders.stream().map(order -> new Decision(
            new Reference(order.orderId(), order.paymentId(), order.approvedAt(), order.currency()), Status.APPLIED, 5000 + order.orderId(),
            RecordedResult.PAID, false, null)).toList());
    }

    private static ContributionMarginOrderFacts order(long id, CurrencyCode currency, int lineCount) {
        var lines = LongStream.rangeClosed(1, lineCount)
            .mapToObj(line -> new Line(new SaleLine(id * 1000 + line, 21, 11L, Money.of(100, currency), 1), Money.of(100, currency))).toList();
        var items = Money.of(100L * lineCount, currency);
        return new ContributionMarginOrderFacts(id, 1000 + id, AT, currency, items, Money.zero(currency), items, lines, List.of());
    }

    /** 식별자가 실제 Snowflake 자릿수(19자리)인 주문. 본문 크기를 재는 데만 쓴다. */
    private static ContributionMarginOrderFacts wideOrder(long n, int lineCount) {
        long base = 1_000_000_000_000_000_000L + n * 1000;
        var price = Money.of(139_000, KRW);
        var lines = LongStream.rangeClosed(1, lineCount)
            .mapToObj(line -> new Line(new SaleLine(base + line, base + 100 + line, base + 200 + line, price, 1), price)).toList();
        var items = price.times(lineCount);
        return new ContributionMarginOrderFacts(base, base + 300, AT, KRW, items, Money.of(3_000, KRW), Money.of(items.amount() + 3_000, KRW), lines, List.of());
    }

    /** SKU 없는 라인, 취소, 복원 미요청 반품과 복원 여부를 확인하지 못한 반품을 함께 담는다. */
    private static ContributionMarginOrderFacts refundedOrder() {
        var lines = List.of(new Line(new SaleLine(1, 21, 11L, Money.of(100, KRW), 3), Money.of(300, KRW)),
            new Line(new SaleLine(2, 22, null, Money.of(200, KRW), 1), Money.of(200, KRW)));
        var refunds = List.of(
            new RecordedRefund(50, RefundKind.CANCELLATION, Money.of(100, KRW), null, RestockState.NOT_APPLICABLE, List.of(new RefundItem(1, 1, null))),
            new RecordedRefund(51, RefundKind.RETURN, Money.of(90, KRW), Money.of(10, KRW), RestockState.NOT_REQUESTED, List.of(new RefundItem(1, 1, 0L))),
            new RecordedRefund(52, RefundKind.RETURN, Money.of(200, KRW), Money.zero(KRW), RestockState.UNKNOWN, List.of(new RefundItem(2, 1, null))));
        return new ContributionMarginOrderFacts(1, 1001, AT, KRW, Money.of(500, KRW), Money.of(30, KRW), Money.of(530, KRW), lines, refunds);
    }

    private static ContributionMarginCohortEvidence resealed(ContributionMarginCohortEvidence evidence, String body) {
        try {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            return with(with(with(evidence, "bodyJson", body), "bodyBytes", bytes.length), "bodySha256", hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** 표식 한 칸만 바꾼 행을 만든다. */
    private static ContributionMarginCohortEvidence with(ContributionMarginCohortEvidence evidence, String component, Object value) {
        try {
            var components = ContributionMarginCohortEvidence.class.getRecordComponents();
            assertThat(components).extracting(RecordComponent::getName).contains(component);
            var arguments = new Object[components.length];
            for (int index = 0; index < components.length; index++) {
                arguments[index] = components[index].getName().equals(component) ? value : components[index].getAccessor().invoke(evidence);
            }
            var types = Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
            return ContributionMarginCohortEvidence.class.getDeclaredConstructor(types).newInstance(arguments);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void assertFailure(ThrowingCallable action, Kind kind) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ContributionMarginSourceFailure.class, failure -> assertThat(failure.kind()).isEqualTo(kind));
    }
}
