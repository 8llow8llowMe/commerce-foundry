package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import feign.Capability;
import feign.Client;
import feign.Request;
import feign.Response;
import java.util.concurrent.TimeUnit;
import org.springframework.cloud.openfeign.FeignBuilderCustomizer;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "${feign-client.target-services.auth-service:auth-service}", contextId = "assistantSalesQuestionExecutionAccessClient",
    configuration = {InternalFeignClientConfiguration.class, AssistantSalesQuestionExecutionAccessClient.NoRedirectConfiguration.class})
public interface AssistantSalesQuestionExecutionAccessClient {

    @GetMapping("/internal/v1/assistant-sales-question-execution-access/{memberId}")
    Response lookup(@PathVariable("memberId") long memberId);

    /** 원래 요청의 타임아웃을 유지하고 이 클라이언트에서만 리다이렉트를 금지한다. */
    final class NoRedirectConfiguration {

        @Bean
        public FeignBuilderCustomizer assistantExecutionAccessNoRedirects() {
            return builder -> builder.addCapability(new NoRedirects());
        }
    }

    final class NoRedirects implements Capability {

        @Override
        public Client enrich(Client client) {
            return (request, options) -> client.execute(request, new Request.Options(
                options.connectTimeoutMillis(), TimeUnit.MILLISECONDS,
                options.readTimeoutMillis(), TimeUnit.MILLISECONDS, false
            ));
        }
    }
}
