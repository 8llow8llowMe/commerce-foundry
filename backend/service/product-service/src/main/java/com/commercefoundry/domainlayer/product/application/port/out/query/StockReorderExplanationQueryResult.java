package com.commercefoundry.domainlayer.product.application.port.out.query;

import java.time.Instant;

public record StockReorderExplanationQueryResult(String explanation, Instant generatedAt) {
}
