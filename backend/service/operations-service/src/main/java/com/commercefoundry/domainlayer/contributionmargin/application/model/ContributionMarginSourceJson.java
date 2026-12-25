package com.commercefoundry.domainlayer.contributionmargin.application.model;

import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.rejected;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

/** 원천 응답과 고정 증거가 함께 쓰는 JSON 값 형식. 식별자는 양수의 10진 문자열만 받는다. */
public final class ContributionMarginSourceJson {

    private ContributionMarginSourceJson() {
    }

    public static CurrencyCode currency(JsonNode node) {
        return CurrencyCode.valueOf(string(node));
    }

    public static Instant instant(JsonNode node) {
        return Instant.parse(string(node));
    }

    public static long id(JsonNode node) {
        String text = string(node);
        long id = Long.parseLong(text);
        if (id <= 0 || !Long.toString(id).equals(text)) {
            throw rejected();
        }
        return id;
    }

    public static String string(JsonNode node) {
        if (!node.isString()) {
            throw rejected();
        }
        return node.stringValue();
    }

    public static JsonNode required(JsonNode object, String name) {
        var node = object.path(name);
        if (node.isMissingNode()) {
            throw rejected();
        }
        return node;
    }

    public static <T> List<T> array(JsonNode node, Function<JsonNode, T> map) {
        if (!node.isArray()) {
            throw rejected();
        }
        List<T> items = new ArrayList<>();
        node.forEach(item -> items.add(map.apply(item)));
        return items;
    }
}
