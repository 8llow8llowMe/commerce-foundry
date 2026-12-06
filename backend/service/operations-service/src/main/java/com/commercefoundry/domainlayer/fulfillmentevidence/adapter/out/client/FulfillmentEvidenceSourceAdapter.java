package com.commercefoundry.domainlayer.fulfillmentevidence.adapter.out.client;

import com.commercefoundry.domainlayer.fulfillmentevidence.adapter.out.client.feign.FulfillmentOrderSourceClient;
import com.commercefoundry.domainlayer.fulfillmentevidence.adapter.out.client.feign.FulfillmentShipmentSourceClient;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException.Reason;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException.Source;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentOrderSourcePort;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentShipmentSourcePort;
import feign.FeignException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@Component
public class FulfillmentEvidenceSourceAdapter implements FulfillmentOrderSourcePort, FulfillmentShipmentSourcePort {

    private final FulfillmentOrderSourceClient orders;
    private final FulfillmentShipmentSourceClient shipments;
    private final CircuitBreakerRegistry registry;
    private final ObjectReader reader;

    public FulfillmentEvidenceSourceAdapter(
        FulfillmentOrderSourceClient orders, FulfillmentShipmentSourceClient shipments, CircuitBreakerRegistry registry, JsonMapper mapper
    ) {
        this.orders = orders;
        this.shipments = shipments;
        this.registry = registry;
        this.reader = mapper.readerFor(JsonNode.class)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    @Override
    public OrderCandidateQueryResult readCandidates(FulfillmentEvidenceQuery query) {
        return read(Source.ORDER,
            () -> orders.readCandidates(query.fromInclusive().toString(), query.cutoffExclusive().toString(), query.limit()),
            body -> candidates(body, query));
    }

    @Override
    public Map<String, ShipmentQueryResult> readShipments(List<String> orderIds) {
        return read(Source.DELIVERY, () -> shipments.readShipments(String.join(",", orderIds)), body -> shipments(body, orderIds));
    }

    private <T> T read(Source source, Supplier<ResponseEntity<String>> request, Function<JsonNode, T> parse) {
        var breaker = registry.circuitBreaker("fulfillment-evidence-" + source.name().toLowerCase(Locale.ROOT));
        try {
            return breaker.executeSupplier(() -> {
                var response = request.get();
                try {
                    return parse.apply(successfulBody(response));
                } catch (JacksonException | IllegalArgumentException | DateTimeParseException exception) {
                    throw new FulfillmentEvidenceSourceException(source, Reason.INVALID_RESPONSE);
                }
            });
        } catch (DecodeException exception) {
            throw new FulfillmentEvidenceSourceException(source, Reason.INVALID_RESPONSE);
        } catch (FeignException exception) {
            throw new FulfillmentEvidenceSourceException(source, reasonForStatus(exception.status()));
        } catch (CallNotPermittedException exception) {
            throw new FulfillmentEvidenceSourceException(source, Reason.UNAVAILABLE);
        }
    }

    private JsonNode successfulBody(ResponseEntity<String> response) {
        require(response != null && response.getStatusCode().value() == 200 && response.getBody() != null);
        var envelope = reader.<JsonNode>readValue(response.getBody());
        require(envelope != null && envelope.isObject());
        var header = envelope.path("dataHeader");
        var body = envelope.path("dataBody");
        require(header.isObject() && requiredBoolean(header.path("success"))
            && header.path("resultCode").isNull() && header.path("resultMessage").isNull() && header.path("fieldErrors").isNull()
            && body.isObject());
        return body;
    }

    private static OrderCandidateQueryResult candidates(JsonNode body, FulfillmentEvidenceQuery query) {
        var rows = body.path("candidates");
        boolean truncated = requiredBoolean(body.path("truncated"));
        boolean missingApprovalEvidence = requiredBoolean(body.path("missingApprovalEvidence"));
        require(rows.isArray() && rows.size() <= query.limit() && (!truncated || rows.size() == query.limit()));

        var candidates = new ArrayList<OrderCandidate>(rows.size());
        var seen = new HashSet<String>();
        Instant previousApproval = null;
        long previousId = 0;
        for (JsonNode row : rows) {
            String orderId = orderId(row.path("orderId"));
            long numericId = Long.parseLong(orderId);
            Instant approvedAt = instant(row.path("approvedAt"));
            require(!approvedAt.isBefore(query.fromInclusive()) && approvedAt.isBefore(query.cutoffExclusive()) && seen.add(orderId));
            if (previousApproval != null) {
                require(approvedAt.isAfter(previousApproval) || (approvedAt.equals(previousApproval) && numericId > previousId));
            }
            candidates.add(new OrderCandidate(orderId, approvedAt));
            previousApproval = approvedAt;
            previousId = numericId;
        }
        return new OrderCandidateQueryResult(List.copyOf(candidates), truncated, missingApprovalEvidence);
    }

    private static Map<String, ShipmentQueryResult> shipments(JsonNode body, List<String> requestedIds) {
        var rows = body.path("items");
        require(rows.isArray() && rows.size() <= requestedIds.size());

        var shipments = new HashMap<String, ShipmentQueryResult>();
        int previousPosition = -1;
        for (JsonNode row : rows) {
            String orderId = orderId(row.path("orderId"));
            int position = requestedIds.indexOf(orderId);
            require(position > previousPosition);
            shipments.put(orderId, new ShipmentQueryResult(instant(row.path("shippedAt")), requiredBoolean(row.path("orderSynced"))));
            previousPosition = position;
        }
        return Map.copyOf(shipments);
    }

    private static Reason reasonForStatus(int status) {
        if (status == 401) {
            return Reason.UNAUTHENTICATED;
        }
        if (status == 403) {
            return Reason.FORBIDDEN;
        }
        if (status >= 400 && status < 500 && status != 408 && status != 429) {
            return Reason.REQUEST_REJECTED;
        }
        return Reason.UNAVAILABLE;
    }

    private static String orderId(JsonNode value) {
        require(value.isString());
        String text = value.stringValue();
        long id = Long.parseLong(text);
        require(id > 0 && Long.toString(id).equals(text));
        return text;
    }

    private static Instant instant(JsonNode value) {
        require(value.isString());
        Instant instant = OffsetDateTime.parse(value.stringValue()).toInstant();
        require(instant.getNano() % 1_000 == 0);
        return instant;
    }

    private static boolean requiredBoolean(JsonNode value) {
        require(value.isBoolean());
        return value.booleanValue();
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("출고 근거 원천 응답이 계약과 다릅니다.");
        }
    }
}
