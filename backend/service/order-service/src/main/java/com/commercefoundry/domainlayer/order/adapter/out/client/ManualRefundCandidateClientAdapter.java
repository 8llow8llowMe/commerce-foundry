package com.commercefoundry.domainlayer.order.adapter.out.client;

import com.commercefoundry.domainlayer.order.adapter.out.client.feign.ManualRefundReconciliationClient;
import com.commercefoundry.domainlayer.order.application.exception.PaymentQueryException;
import com.commercefoundry.domainlayer.order.application.exception.PaymentQueryException.Failure;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundCandidatePort;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage.Candidate;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage.SourceStatus;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundScanCursor;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.ArrayList;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class ManualRefundCandidateClientAdapter implements ManualRefundCandidatePort {

    private static final Pattern DECIMAL_ID = Pattern.compile("0|[1-9][0-9]{0,18}");
    private final ManualRefundReconciliationClient client;
    private final CircuitBreaker circuit;

    public ManualRefundCandidateClientAdapter(ManualRefundReconciliationClient client, CircuitBreakerRegistry circuits) {
        this.client = client;
        this.circuit = circuits.circuitBreaker("payment-manual-refund-reconciliation");
    }

    @Override
    public ManualRefundCandidatePage readPage(ManualRefundScanCursor cursor) {
        try {
            return circuit.executeSupplier(() -> parse(client.candidates(cursor.afterClaimId(), cursor.upperClaimId(), ManualRefundCandidatePage.PAGE_SIZE), cursor));
        } catch (PaymentQueryException exception) {
            throw exception;
        } catch (FeignException.FeignClientException exception) {
            throw new PaymentQueryException(exception.status() == 401 || exception.status() == 403 ? Failure.UNAUTHORIZED : Failure.REJECTED);
        } catch (RuntimeException exception) {
            throw new PaymentQueryException(Failure.UNAVAILABLE);
        }
    }

    private static ManualRefundCandidatePage parse(JsonNode response, ManualRefundScanCursor cursor) {
        try {
            var success = response.path("dataHeader").path("success");
            var body = response.path("dataBody");
            var items = body.path("items");
            if (!success.isBoolean() || !success.booleanValue() || !body.isObject() || !items.isArray() || items.size() > ManualRefundCandidatePage.PAGE_SIZE) {
                throw new IllegalArgumentException("invalid refund candidate envelope");
            }

            var candidates = new ArrayList<Candidate>(items.size());
            for (JsonNode item : items) {
                candidates.add(new Candidate(readId(item.path("claimId")), readId(item.path("paymentId")), SourceStatus.valueOf(readText(item.path("status")))));
            }
            var next = body.path("nextAfterClaimId");
            var page = new ManualRefundCandidatePage(readId(body.path("upperClaimId")), candidates, next.isNull() ? null : readId(next));
            page.validate(cursor);
            return page;
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new PaymentQueryException(Failure.CONTRACT_VIOLATION);
        }
    }

    private static long readId(JsonNode node) {
        String value = readText(node);
        if (!DECIMAL_ID.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid decimal identifier");
        }
        return Long.parseLong(value);
    }

    private static String readText(JsonNode node) {
        if (!node.isString()) {
            throw new IllegalArgumentException("string required");
        }
        return node.asString();
    }
}
