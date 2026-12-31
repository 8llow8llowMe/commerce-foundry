package com.commercefoundry.domainlayer.conversation.adapter.out.client.feign;

import feign.Logger;
import feign.Request;
import feign.Response;
import feign.Retryer;
import java.util.concurrent.TimeUnit;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

@FeignClient(name = "${feign-client.target-services.product-service:product-service}", contextId = "supportPublicCatalogClient",
    configuration = SupportPublicCatalogClient.ReadConfiguration.class)
public interface SupportPublicCatalogClient {

    @GetMapping("/api/v1/products/{productId}")
    Response product(@PathVariable("productId") long productId, @RequestHeader("Accept-Language") String language);

    @GetMapping("/api/v1/products/{productId}/size-chart")
    Response sizeChart(@PathVariable("productId") long productId, @RequestHeader("Accept-Language") String language);

    /** 공개 읽기에는 호출자 자격증명 없이 제한 시간만 적용한다. */
    final class ReadConfiguration {
        @Bean
        public Request.Options catalogReadOptions() {
            // 모델 선택 뒤 같은 근거를 세 번까지 읽는다 — 짧게 잡아 고객 요청이 게이트웨이 제한 시간을 넘길 가능성을 줄인다(#222)
            return new Request.Options(1, TimeUnit.SECONDS, 1, TimeUnit.SECONDS, false);
        }

        @Bean
        public Retryer catalogReadRetryer() {
            return Retryer.NEVER_RETRY;
        }

        @Bean
        public Logger.Level catalogReadLogging() {
            return Logger.Level.NONE;
        }
    }
}
