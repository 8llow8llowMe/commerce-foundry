package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.feign;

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
import org.springframework.web.bind.annotation.RequestParam;

/** product 재주문 추천 스냅숏 확인용 내부 읽기(#940). 허용 호출자는 SERVICE_operations-service다. */
@FeignClient(name = "${feign-client.target-services.product-service:product-service}",
    contextId = "reorderExplanationSnapshotClient",
    configuration = {InternalFeignClientConfiguration.class, ReorderExplanationSnapshotClient.NoRedirectConfiguration.class})
public interface ReorderExplanationSnapshotClient {

    /** 상태와 JSON 타입을 보존하도록 원시 응답을 받는다. 본문 상한과 닫기는 어댑터가 맡는다. */
    @GetMapping("/internal/v1/stocks/reorder-suggestions/{skuId}/explanation-input")
    Response get(@PathVariable("skuId") long skuId, @RequestParam("calculatedAt") String calculatedAt);

    /** 이 내부 클라이언트에만 적용한다. 서비스 JWT가 처음 요청한 대상과 경로에 머물도록 한다. */
    final class NoRedirectConfiguration {

        @Bean
        public FeignBuilderCustomizer reorderExplanationNoRedirects() {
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
