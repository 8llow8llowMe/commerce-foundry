package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client;

import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.currency;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.id;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.instant;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.outOfBounds;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.rejected;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.required;

import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.ContributionMarginPaymentApprovalSourceClient;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort;
import java.time.Instant;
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
    private static final Map<Integer, String> BOUNDS_CODES = Map.of(400, "PAYMENT_131", 409, "PAYMENT_022");

    private final ContributionMarginPaymentApprovalSourceClient client;
    private final ContributionMarginSourceInternalResponseSupport support;

    @Override
    public List<Reference> findApprovals(Query query) {
        var body = support.jsonBody("payment-service", INCONSISTENT_PAYMENT, BOUNDS_CODES, () -> client.findApprovals(query.from().toString(), query.to().toString(),
            query.currency() == null ? null : query.currency().name()));
        try {
            var echoedCurrency = required(body, "currency");
            if (!query.from().equals(instant(body.path("from"))) || !query.to().equals(instant(body.path("to")))
                || query.currency() != (echoedCurrency.isNull() ? null : currency(echoedCurrency))
                || instant(body.path("observedAt")).isBefore(query.to())) {
                throw rejected();
            }
            return references(query, body.path("references"));
        } catch (IllegalArgumentException | DateTimeParseException invalid) {
            throw rejected();
        }
    }

    private static List<Reference> references(Query query, JsonNode rows) {
        if (!rows.isArray()) {
            throw rejected();
        }
        if (rows.size() > MAX_REFERENCES) {
            throw outOfBounds();
        }
        List<Reference> references = new ArrayList<>(rows.size());
        Set<Long> orderIds = new HashSet<>();
        Set<Long> paymentIds = new HashSet<>();
        Instant previousTime = query.from();
        long previousPayment = 0;
        for (var row : rows) {
            var approval = new Reference(id(row.path("orderId")), id(row.path("paymentId")), instant(row.path("approvedAt")), currency(row.path("currency")));
            var approvedAt = approval.approvedAt();
            if (!query.contains(approvedAt) || (query.currency() != null && query.currency() != approval.currency())
                || approvedAt.isBefore(previousTime) || (approvedAt.equals(previousTime) && approval.paymentId() <= previousPayment)
                || !orderIds.add(approval.orderId()) || !paymentIds.add(approval.paymentId())) {
                throw rejected();
            }
            references.add(approval);
            previousTime = approvedAt;
            previousPayment = approval.paymentId();
        }
        return List.copyOf(references);
    }
}
