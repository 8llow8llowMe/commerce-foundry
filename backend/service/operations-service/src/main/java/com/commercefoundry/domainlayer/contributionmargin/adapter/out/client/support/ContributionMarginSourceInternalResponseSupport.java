package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import feign.FeignException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ContributionMarginSourceInternalResponseSupport {

    private final CircuitBreakerRegistry registry;

    /** 조회 장애와 원천 응답 계약 위반을 구분하며 원격 본문·원인은 버린다. */
    public <T> T body(String service, Supplier<Response<T>> call) {
        Response<T> response;
        try {
            response = registry.circuitBreaker(service).executeSupplier(call);
        } catch (DecodeException | FeignException.FeignClientException exception) {
            throw new ContributionMarginSourceFailure(Kind.REJECTED);
        } catch (FeignException | CallNotPermittedException exception) {
            throw new ContributionMarginSourceFailure(Kind.UNAVAILABLE);
        }
        if (response == null || response.dataHeader() == null || !response.dataHeader().success() || response.dataBody() == null) {
            throw new ContributionMarginSourceFailure(Kind.REJECTED);
        }
        return response.dataBody();
    }
}
