package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.order.application.command.OrderContributionObservationQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@Component
public class OrderContributionObservationRequestReader {

    private final ObjectReader reader;

    public OrderContributionObservationRequestReader(JsonMapper mapper) {
        reader = mapper.readerFor(OrderContributionObservationInternalRequest.class)
            .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    public OrderContributionObservationQuery read(byte[] body) {
        OrderContributionObservationInternalRequest request;
        try {
            request = reader.readValue(body);
        } catch (JacksonException malformed) {
            throw new OrderException(OrderErrorCode.INVALID_REQUEST);
        }
        if (request == null) {
            throw new OrderException(OrderErrorCode.INVALID_REQUEST);
        }
        return request.toQuery();
    }
}
