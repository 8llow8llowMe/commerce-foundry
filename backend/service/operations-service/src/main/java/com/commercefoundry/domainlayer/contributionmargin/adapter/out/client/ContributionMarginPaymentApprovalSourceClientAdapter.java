package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client;

import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.outOfBounds;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.rejected;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.currency;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.id;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.instant;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.required;
import static com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.MAX_APPROVALS;

import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.ContributionMarginPaymentApprovalSourceClient;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
@RequiredArgsConstructor
public class ContributionMarginPaymentApprovalSourceClientAdapter implements ContributionMarginPaymentApprovalSourcePort {

    private static final String INCONSISTENT_PAYMENT = "PAYMENT_023";
    private static final Map<Integer, String> BOUNDS_CODES = Map.of(400, "PAYMENT_131");
    /** payment-service가 정한 페이지 크기. */
    private static final int PAGE_SIZE = 500;

    private final ContributionMarginPaymentApprovalSourceClient client;
    private final ContributionMarginSourceInternalResponseSupport support;

    @Override
    public List<Reference> findApprovals(Query query) {
        List<Reference> approvals = new ArrayList<>();
        Set<Long> orderIds = new HashSet<>();
        Set<Long> paymentIds = new HashSet<>();
        Reference cursor = null;
        do {
            var body = fetch(query, cursor);
            try {
                verifyEnvelope(query, body);
                var page = references(query, body.path("references"));
                for (var approval : page) {
                    // 앞 페이지의 마지막 행에 이어 순서와 중복을 본다.
                    if ((!approvals.isEmpty() && !isAfter(approvals.getLast(), approval))
                        || !orderIds.add(approval.orderId()) || !paymentIds.add(approval.paymentId())) {
                        throw rejected();
                    }
                    approvals.add(approval);
                }
                cursor = cursor(required(body, "next"), page);
            } catch (IllegalArgumentException | DateTimeParseException invalid) {
                throw rejected();
            }
            if (cursor != null && approvals.size() >= MAX_APPROVALS) {
                throw outOfBounds();
            }
        } while (cursor != null);
        return List.copyOf(approvals);
    }

    private JsonNode fetch(Query query, Reference cursor) {
        return support.jsonBody("payment-service", INCONSISTENT_PAYMENT, BOUNDS_CODES, () -> client.findApprovals(
            query.from().toString(), query.to().toString(), query.currency() == null ? null : query.currency().name(),
            cursor == null ? null : cursor.approvedAt().toString(), cursor == null ? null : Long.toString(cursor.paymentId())));
    }

    private static void verifyEnvelope(Query query, JsonNode body) {
        var echoedCurrency = required(body, "currency");
        if (!query.from().equals(instant(body.path("from"))) || !query.to().equals(instant(body.path("to")))
            || query.currency() != (echoedCurrency.isNull() ? null : currency(echoedCurrency))
            || instant(body.path("observedAt")).isBefore(query.to())) {
            throw rejected();
        }
    }

    private static List<Reference> references(Query query, JsonNode rows) {
        if (!rows.isArray() || rows.size() > PAGE_SIZE) {
            throw rejected();
        }
        List<Reference> references = new ArrayList<>(rows.size());
        for (var row : rows) {
            var approval = new Reference(id(row.path("orderId")), id(row.path("paymentId")), instant(row.path("approvedAt")), currency(row.path("currency")));
            if (!query.contains(approval.approvedAt()) || (query.currency() != null && query.currency() != approval.currency())) {
                throw rejected();
            }
            references.add(approval);
        }
        return references;
    }

    private static boolean isAfter(Reference previous, Reference approval) {
        int order = approval.approvedAt().compareTo(previous.approvedAt());
        return order > 0 || (order == 0 && approval.paymentId() > previous.paymentId());
    }

    /** 뒤에 더 있으면 가득 찬 페이지의 마지막 행이어야 한다. 다른 값을 따라가면 승인을 건너뛴다. */
    private static Reference cursor(JsonNode next, List<Reference> page) {
        if (next.isNull()) {
            return null;
        }
        if (page.size() != PAGE_SIZE || !page.getLast().approvedAt().equals(instant(next.path("approvedAt")))
            || page.getLast().paymentId() != id(next.path("paymentId"))) {
            throw rejected();
        }
        return page.getLast();
    }
}
