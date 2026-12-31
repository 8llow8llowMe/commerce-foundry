package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportPublicCatalogClient;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Cell;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Column;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Missing;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.OptionGroup;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.OptionValue;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Product;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Row;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SaleStatus;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SizeChart;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Sku;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Unit;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Component
public class PublicCatalogEvidenceClientAdapter implements PublicCatalogEvidencePort {

    // 공개 상세에는 근거에서 제외하는 최대 200,000자의 HTML 본문과 콘텐츠 블록도 포함된다.
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final BigDecimal MAX_MEASUREMENT = new BigDecimal("9999.99");
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
            DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .build();

    private final SupportPublicCatalogClient client;
    private final CircuitBreaker circuitBreaker;

    public PublicCatalogEvidenceClientAdapter(SupportPublicCatalogClient client, CircuitBreakerRegistry circuits) {
        this.client = client;
        this.circuitBreaker = circuits.circuitBreaker("product-service");
    }

    /**
     * 원천에 닿지 못한 읽기(전송 실패 · 시간 초과 · 5xx)만 서킷 실패로 센다. 상품은 고객 질문이 정하므로,
     * 없는 상품이나 한 상품의 잘못된 응답을 세면 그 질문을 반복하는 것만으로 모든 상품 조회가 막힌다.
     */
    @Override
    public PublicCatalogEvidence read(Query query) {
        try {
            return circuitBreaker.executeSupplier(() -> fetch(query));
        } catch (SourceUnreachableException failure) {
            return failure.evidence;
        } catch (CallNotPermittedException open) {
            log.warn("product-service public catalog circuit is open.");
            return Missing.UNAVAILABLE;
        }
    }

    private PublicCatalogEvidence fetch(Query query) {
        String language = query.language() == Language.EN ? "en" : "ko";
        try (var response = switch (query.resource()) {
            case PRODUCT -> client.product(query.productId(), language);
            case SIZE_CHART -> client.sizeChart(query.productId(), language);
        }) {
            if (response.status() == 408 || response.status() == 504) {
                throw new SourceUnreachableException(Missing.TIMEOUT);
            }
            if (response.status() >= 500) {
                throw new SourceUnreachableException(Missing.UNAVAILABLE);
            }
            if ((response.status() != 200 && response.status() != 404) || response.body() == null) {
                return Missing.UNAVAILABLE;
            }
            byte[] bytes = response.body().asInputStream().readNBytes(MAX_RESPONSE_BYTES + 1);
            if (bytes.length > MAX_RESPONSE_BYTES) {
                return Missing.UNAVAILABLE;
            }
            return evidence(query, response.status(), JSON.readTree(bytes));
        } catch (FeignException failure) {
            throw new SourceUnreachableException(failure.getCause() instanceof SocketTimeoutException ? Missing.TIMEOUT : Missing.UNAVAILABLE);
        } catch (SocketTimeoutException failure) {
            throw new SourceUnreachableException(Missing.TIMEOUT);
        } catch (IOException failure) {
            throw new SourceUnreachableException(Missing.UNAVAILABLE);
        } catch (JacksonException | IllegalArgumentException failure) {
            return Missing.UNAVAILABLE;
        }
    }

    /** 서킷이 실패로 세게 하는 신호. 이 클래스 밖으로 나가지 않으며 원천의 메시지나 주소를 싣지 않는다. */
    private static final class SourceUnreachableException extends RuntimeException {
        private final transient PublicCatalogEvidence evidence;

        private SourceUnreachableException(PublicCatalogEvidence evidence) {
            super(null, null, false, false);
            this.evidence = evidence;
        }
    }

    private static PublicCatalogEvidence evidence(Query query, int status, JsonNode envelope) {
        if (envelope == null || !envelope.isObject()) {
            return Missing.UNAVAILABLE;
        }
        var header = envelope.path("dataHeader");
        var success = header.path("success");
        var body = envelope.path("dataBody");
        if (status == 404) {
            return success.isBoolean() && !success.booleanValue() && "PRODUCT_001".equals(header.path("resultCode").stringValue())
                && body.isNull() ? Missing.NOT_PUBLIC_OR_MISSING : Missing.UNAVAILABLE;
        }
        if (!success.isBoolean() || !success.booleanValue() || header.hasNonNull("resultCode")) {
            return Missing.UNAVAILABLE;
        }
        if (body.isNull() && query.resource() == Resource.SIZE_CHART) {
            return Missing.NO_SIZE_CHART;
        }
        String productId = Long.toString(query.productId());
        if (!body.isObject() || !productId.equals(body.path("productId").stringValue())) {
            return Missing.UNAVAILABLE;
        }
        return switch (query.resource()) {
            case PRODUCT -> product(productId, body);
            case SIZE_CHART -> sizeChart(productId, body);
        };
    }

    private static Product product(String id, JsonNode body) {
        var groups = items(body, "optionGroups", group -> new OptionGroup(id(group, "optionGroupId"), text(group, "name"),
            items(group, "values", value -> new OptionValue(id(value, "optionValueId"), text(value, "name")))));
        var skus = items(body, "skus", sku -> new Sku(id(sku, "skuId"), items(sku, "optionValueIds", PublicCatalogEvidenceClientAdapter::id),
            SaleStatus.valueOf(text(sku.path("saleStatus"), "code"))));
        var values = groups.stream().flatMap(group -> group.values().stream()).map(OptionValue::id).collect(Collectors.toSet());
        if (skus.stream().anyMatch(sku -> !values.containsAll(sku.optionValueIds()))) {
            throw invalidResponse();
        }
        var status = SaleStatus.valueOf(text(body.path("saleStatus"), "code"));
        return new Product("public-product:" + id, text(body, "name"), status, groups, skus);
    }

    private static SizeChart sizeChart(String id, JsonNode body) {
        var unit = Unit.valueOf(text(body.path("displayUnit"), "code"));
        var columns = items(body, "columns", column -> new Column(id(column, "columnId"), text(column, "name")));
        var rows = items(body, "rows", row -> new Row(text(row, "sizeLabel"),
            items(row, "cells", cell -> new Cell(id(cell, "columnId"), measurement(cell)))));
        var columnIds = columns.stream().map(Column::id).collect(Collectors.toSet());
        if (columnIds.isEmpty() || columnIds.size() != columns.size() || rows.isEmpty()
            || rows.stream().anyMatch(row -> row.cells().size() != columns.size()
                || !columnIds.equals(row.cells().stream().map(Cell::columnId).collect(Collectors.toSet())))) {
            throw invalidResponse();
        }
        return new SizeChart("public-size-chart:" + id, unit, columns, rows);
    }

    private static BigDecimal measurement(JsonNode cell) {
        var value = cell.path("value");
        if (!value.isNumber()) {
            throw invalidResponse();
        }
        var measurement = value.decimalValue();
        if (measurement.signum() <= 0 || measurement.compareTo(MAX_MEASUREMENT) > 0 || measurement.stripTrailingZeros().scale() > 2) {
            throw invalidResponse();
        }
        return measurement;
    }

    private static <T> List<T> items(JsonNode body, String field, Function<JsonNode, T> mapper) {
        var array = body.path(field);
        if (!array.isArray()) {
            throw invalidResponse();
        }
        return StreamSupport.stream(array.spliterator(), false).map(mapper).toList();
    }

    private static String id(JsonNode record, String field) {
        return id(record.path(field));
    }

    private static String id(JsonNode node) {
        String value = node.stringValue();
        if (value == null || value.length() > 19 || !value.matches("[1-9][0-9]*") || Long.parseLong(value) <= 0) {
            throw invalidResponse();
        }
        return value;
    }

    private static String text(JsonNode object, String field) {
        String value = object.path(field).stringValue();
        if (value == null || value.isBlank()) {
            throw invalidResponse();
        }
        return value;
    }

    private static IllegalArgumentException invalidResponse() {
        return new IllegalArgumentException("Invalid public catalog evidence response");
    }
}
