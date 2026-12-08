package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign;

import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "contributionMarginOrderCohortSourceClient",
    configuration = InternalFeignClientConfiguration.class)
public interface ContributionMarginOrderCohortSourceClient {

    @PostMapping(path = "/internal/v1/orders/contribution-cohort-observations/query", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> observe(@RequestBody ObservationRequest request);

    record ObservationRequest(String from, String to, String currency, List<ApprovalReference> expectedApprovals) {

        public static ObservationRequest of(Query query, List<ApprovalReference> references) {
            String currency = query.currency() == null ? null : query.currency().name();
            return new ObservationRequest(query.from().toString(), query.to().toString(), currency, references);
        }
    }

    record ApprovalReference(String orderId, String paymentId, String approvedAt, String currency) {
    }
}
