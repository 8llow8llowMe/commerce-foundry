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
            return new Request.Options(2, TimeUnit.SECONDS, 3, TimeUnit.SECONDS, false);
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
