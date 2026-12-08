package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client;

import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.array;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.id;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.instant;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.rejected;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.required;

import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.ContributionMarginOrderSourceClient;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginOrderFactsJson;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort;
import java.time.format.DateTimeParseException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ContributionMarginOrderSourceClientAdapter implements ContributionMarginOrderSourcePort {

    private static final String INCONSISTENT_ORDER = "ORDER_067";

    private final ContributionMarginOrderSourceClient client;
    private final ContributionMarginSourceInternalResponseSupport support;

    @Override
    public Page findOrders(Query query, Cursor after) {
        var body = support.jsonBody("order-service", INCONSISTENT_ORDER, () -> client.findOrders(query.from().toString(), query.to().toString(),
            query.currency() == null ? null : query.currency().name(), PAGE_SIZE, after == null ? null : after.approvedAt().toString(),
            after == null ? null : Long.toString(after.approvalId())));
        try {
            var next = required(body, "next");
            return new Page(array(body.path("orders"), ContributionMarginOrderFactsJson::read),
                next.isNull() ? null : new Cursor(instant(next.path("approvedAt")), id(next.path("approvalId"))));
        } catch (IllegalArgumentException | DateTimeParseException exception) {
            throw rejected();
        }
    }
}
