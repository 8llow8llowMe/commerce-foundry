package com.commercefoundry.domainlayer.product.adapter.out.client.support;

import feign.Response;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

@Component
public class StockReorderExplanationListResponseSupport {

    public static final String CIRCUIT_BREAKER = "reorder-explanation-results-operations-service";
    private static final int MAX_BODY_BYTES = 256 * 1024;

    private final CircuitBreaker breaker;

    public StockReorderExplanationListResponseSupport(CircuitBreakerRegistry registry) {
        var config = CircuitBreakerConfig.from(registry.getDefaultConfig())
            .ignoreException(error -> error instanceof RemoteStatus remote && remote.status >= 400 && remote.status < 500)
            .build();
        breaker = registry.circuitBreaker(CIRCUIT_BREAKER, config);
    }

    public byte[] read(Supplier<Response> request) {
        return breaker.executeSupplier(() -> receive(request));
    }

    private static byte[] receive(Supplier<Response> request) {
        try (var response = request.get()) {
            if (response.status() != 200) {
                throw new RemoteStatus(response.status());
            }
            if (response.body() == null) {
                return new byte[0];
            }
            byte[] body = response.body().asInputStream().readNBytes(MAX_BODY_BYTES + 1);
            return body.length <= MAX_BODY_BYTES ? body : new byte[0];
        } catch (IOException unavailable) {
            throw new UncheckedIOException(unavailable);
        }
    }

    private static final class RemoteStatus extends RuntimeException {
        private final int status;

        private RemoteStatus(int status) {
            this.status = status;
        }
    }
}
