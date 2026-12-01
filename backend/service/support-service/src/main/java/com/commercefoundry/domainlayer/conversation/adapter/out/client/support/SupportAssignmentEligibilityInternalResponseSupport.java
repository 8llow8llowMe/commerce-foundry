package com.commercefoundry.domainlayer.conversation.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Slf4j
@Component
public class SupportAssignmentEligibilityInternalResponseSupport {

    private final CircuitBreaker circuitBreaker;

    public SupportAssignmentEligibilityInternalResponseSupport(CircuitBreakerRegistry registry) {
        this.circuitBreaker = registry.circuitBreaker("auth-service");
    }

    public boolean lookup(Supplier<Response<JsonNode>> request) {
        try {
            return circuitBreaker.executeSupplier(() -> toEligibility(request.get()));
        } catch (FeignException exception) {
            log.warn("auth-service support assignment eligibility lookup failed. status={}, type={}", exception.status(), exception.getClass().getSimpleName());
            throw new ConversationException(ConversationErrorCode.ASSIGNMENT_AUTH_UNAVAILABLE, exception);
        } catch (CallNotPermittedException exception) {
            log.warn("auth-service support assignment eligibility circuit is open.");
            throw new ConversationException(ConversationErrorCode.ASSIGNMENT_AUTH_UNAVAILABLE, exception);
        }
    }

    private static boolean toEligibility(Response<JsonNode> response) {
        if (response != null && response.dataHeader() != null && response.dataHeader().success() && response.dataBody() != null) {
            JsonNode eligible = response.dataBody().path("eligible");
            if (eligible.isBoolean()) {
                return eligible.booleanValue();
            }
        }
        log.warn("auth-service support assignment eligibility response violated its contract.");
        throw new ConversationException(ConversationErrorCode.ASSIGNMENT_AUTH_UNAVAILABLE);
    }
}
