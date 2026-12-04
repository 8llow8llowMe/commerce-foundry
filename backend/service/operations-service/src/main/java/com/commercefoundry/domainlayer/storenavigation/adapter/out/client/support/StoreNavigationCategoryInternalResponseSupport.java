package com.commercefoundry.domainlayer.storenavigation.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.storenavigation.application.exception.StoreNavigationErrorCode;
import com.commercefoundry.domainlayer.storenavigation.application.exception.StoreNavigationException;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class StoreNavigationCategoryInternalResponseSupport {
    private final CircuitBreaker circuitBreaker;

    public StoreNavigationCategoryInternalResponseSupport(CircuitBreakerRegistry registry) {
        this.circuitBreaker = registry.circuitBreaker("product-service");
    }

    public Response<List<String>> call(Supplier<Response<List<String>>> remoteCall) {
        try {
            return circuitBreaker.executeSupplier(remoteCall);
        } catch (FeignException exception) {
            log.warn("store navigation category lookup failed. status={}", exception.status());
            throw new StoreNavigationException(StoreNavigationErrorCode.CATEGORY_LOOKUP_UNAVAILABLE, exception);
        } catch (CallNotPermittedException exception) {
            log.warn("store navigation category lookup product-service circuit open");
            throw new StoreNavigationException(StoreNavigationErrorCode.CATEGORY_LOOKUP_UNAVAILABLE, exception);
        }
    }
}
