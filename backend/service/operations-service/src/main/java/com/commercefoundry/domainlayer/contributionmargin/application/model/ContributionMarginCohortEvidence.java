package com.commercefoundry.domainlayer.contributionmargin.application.model;

import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.outOfBounds;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.rejected;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.array;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.id;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.instant;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.required;

import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Observation;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Status;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort.Approval;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort.Cohort;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 한 작업의 모든 시도가 함께 쓰는 고정 증거 v1. 본문만 null이면 고정 표식은 남고 자료가 소실된 상태다.
 * 본문은 주문·결제 식별자와 금액을 담으므로 문자열 표현이나 로그에 싣지 않는다.
 */
public record ContributionMarginCohortEvidence(
    long jobId, String jobType, Instant from, Instant to, CurrencyCode currency, int requestVersion, int formatVersion,
    int approvalCount, Instant orderReadStartedAt, int pinnedAttempt, int bodyBytes, String bodySha256, String bodyJson
) {

    public static final int FORMAT_VERSION = 1;
    public static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static ContributionMarginCohortEvidence capture(long jobId, int attempt, Query query, ContributionMarginCohortComparison comparison) {
        var observation = comparison.observation();
        if (!comparison.isComplete() || !observation.query().equals(query)
            || observation.expectedDecisions().stream().anyMatch(decision -> decision.status() != Status.APPLIED || decision.orderPaymentId() == null)) {
            throw rejected();
        }
        // 주문 서비스의 시각은 나노초까지 올 수 있다. 칸과 본문이 어긋나지 않게 timestamptz 정밀도로 맞춘다.
        Instant startedAt = observation.readStartedAt().truncatedTo(ChronoUnit.MICROS);
        String json = writeBody(jobId, query, startedAt, observation);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BODY_BYTES) {
            throw outOfBounds();
        }
        var evidence = new ContributionMarginCohortEvidence(jobId, ContributionMarginReportJob.TYPE, query.from(), query.to(), query.currency(),
            ContributionMarginReportJob.PAYLOAD_VERSION, FORMAT_VERSION, observation.expectedDecisions().size(), startedAt, attempt,
            bytes.length, sha256(bytes), json);
        // 고정한 뒤에는 고칠 수 없으므로 같은 자료로 되읽히는 증거만 내보낸다.
        if (!evidence.toCohort(jobId, query).orders().equals(observation.paidOrders())) {
            throw rejected();
        }
        return evidence;
    }

    /** 표식과 본문이 요청한 작업의 것인지 모두 확인한다. 하나라도 어긋나면 빈 코호트로 대체하지 않고 거절한다. */
    public Cohort toCohort(long jobId, Query query) {
        if (!matchesRequest(jobId, query) || !hasIntactBody()) {
            throw rejected();
        }
        try {
            JsonNode body = JSON.readTree(bodyJson);
            var approvals = Set.copyOf(array(body.path("approvals"), ContributionMarginCohortEvidence::readApproval));
            var orders = array(body.path("orders"), ContributionMarginOrderFactsJson::read);
            if (!matchesHeader(body) || approvals.size() != approvalCount || orders.size() != approvalCount
                || !approvals.equals(orders.stream().map(Approval::of).collect(Collectors.toSet()))) {
                throw rejected();
            }
            return new Cohort(query, approvals, orders);
        } catch (JacksonException | IllegalArgumentException | DateTimeException invalid) {
            throw rejected();
        }
    }

    private boolean matchesRequest(long expectedJobId, Query query) {
        return jobId == expectedJobId && ContributionMarginReportJob.TYPE.equals(jobType)
            && requestVersion == ContributionMarginReportJob.PAYLOAD_VERSION && formatVersion == FORMAT_VERSION
            && query.from().equals(from) && query.to().equals(to) && query.currency() == currency && !orderReadStartedAt.isBefore(to);
    }

    private boolean hasIntactBody() {
        if (bodyJson == null) {
            return false;
        }
        byte[] bytes = bodyJson.getBytes(StandardCharsets.UTF_8);
        return bytes.length == bodyBytes && sha256(bytes).equals(bodySha256);
    }

    private boolean matchesHeader(JsonNode body) {
        var version = body.path("version");
        var bodyCurrency = required(body, "currency");
        return version.isInt() && version.intValue() == formatVersion && id(body.path("jobId")) == jobId
            && instant(body.path("from")).equals(from) && instant(body.path("to")).equals(to)
            && (bodyCurrency.isNull() ? null : ContributionMarginSourceJson.currency(bodyCurrency)) == currency
            && instant(body.path("orderReadStartedAt")).equals(orderReadStartedAt);
    }

    private static Approval readApproval(JsonNode node) {
        return new Approval(id(node.path("orderId")), id(node.path("paymentId")), instant(node.path("approvedAt")),
            ContributionMarginSourceJson.currency(node.path("currency")));
    }

    private static String writeBody(long jobId, Query query, Instant startedAt, Observation observation) {
        var body = JSON.createObjectNode().put("version", FORMAT_VERSION).put("jobId", Long.toString(jobId))
            .put("from", query.from().toString()).put("to", query.to().toString())
            .put("currency", query.currency() == null ? null : query.currency().name()).put("orderReadStartedAt", startedAt.toString());
        var approvals = body.putArray("approvals");
        for (var decision : observation.expectedDecisions()) {
            var reference = decision.reference();
            approvals.addObject().put("orderId", Long.toString(reference.orderId())).put("paymentId", Long.toString(reference.paymentId()))
                .put("approvedAt", reference.approvedAt().toString()).put("currency", reference.currency().name())
                .put("orderPaymentId", Long.toString(decision.orderPaymentId()));
        }
        var orders = body.putArray("orders");
        observation.paidOrders().forEach(order -> ContributionMarginOrderFactsJson.write(orders.addObject(), order));
        return JSON.writeValueAsString(body);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
        }
    }

    @Override
    public String toString() {
        return "ContributionMarginCohortEvidence[jobId=%d, formatVersion=%d, approvalCount=%d, bodyBytes=%d, bodyPresent=%b]"
            .formatted(jobId, formatVersion, approvalCount, bodyBytes, bodyJson != null);
    }
}
