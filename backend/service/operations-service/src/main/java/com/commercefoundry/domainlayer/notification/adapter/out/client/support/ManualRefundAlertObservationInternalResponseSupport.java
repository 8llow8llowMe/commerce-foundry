package com.commercefoundry.domainlayer.notification.adapter.out.client.support;

import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation.Bucket;
import java.time.Instant;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** #910 C1의 고정 응답을 업무 관측으로 바꾼다. */
@Component
public class ManualRefundAlertObservationInternalResponseSupport {

    private static final Pattern UTC_MICROSECOND =
        Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-5][0-9](?:\\.[0-9]{1,6})?Z");

    public ManualRefundAlertObservation parse(ResponseEntity<JsonNode> response) {
        if (response == null || !HttpStatus.OK.equals(response.getStatusCode()) || response.getBody() == null) {
            throw invalidResponse();
        }

        JsonNode root = exactObject(response.getBody(), 2);
        JsonNode success = root.path("dataHeader").path("success");
        if (!success.isBoolean() || !success.booleanValue()) {
            throw invalidResponse();
        }
        JsonNode body = exactObject(root.path("dataBody"), 5);
        return new ManualRefundAlertObservation(instant(body.path("observedAt")), integer(body.path("scanGeneration")),
            bucket(body.path("permanentDivergence")), bucket(body.path("restorationFailed")), bucket(body.path("orderCleanupFailed")));
    }

    private static Bucket bucket(JsonNode field) {
        JsonNode node = exactObject(field, 2);
        JsonNode oldest = node.path("oldestAt");
        return new Bucket(integer(node.path("count")), oldest.isNull() ? null : instant(oldest));
    }

    private static JsonNode exactObject(JsonNode node, int size) {
        if (!node.isObject() || node.size() != size) {
            throw invalidResponse();
        }
        return node;
    }

    private static long integer(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw invalidResponse();
        }
        return node.longValue();
    }

    private static Instant instant(JsonNode node) {
        if (!node.isString() || !UTC_MICROSECOND.matcher(node.stringValue()).matches()) {
            throw invalidResponse();
        }
        return Instant.parse(node.stringValue());
    }

    private static IllegalArgumentException invalidResponse() {
        return new IllegalArgumentException("Invalid manual refund observation response");
    }
}
