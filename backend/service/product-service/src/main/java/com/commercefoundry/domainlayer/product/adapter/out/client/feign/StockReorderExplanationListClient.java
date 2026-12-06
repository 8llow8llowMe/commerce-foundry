package com.commercefoundry.domainlayer.product.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import feign.Logger;
import feign.Request;
import feign.Response;
import feign.Retryer;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "${feign-client.target-services.operations-service:operations-service}", contextId = "stockReorderExplanationListClient",
    configuration = {InternalFeignClientConfiguration.class, StockReorderExplanationListClient.Settings.class})
public interface StockReorderExplanationListClient {

    @PostMapping("/internal/v1/reorder-explanations/results")
    Response findVisible(@RequestBody Lookup lookup);

    record Lookup(String calculatedAt, List<Long> skuIds, long requestedByMemberId) {
    }

    final class Settings {

        @Bean
        public Request.Options reorderExplanationListOptions() {
            // 설명만 보조 조회하므로 기존 목록이 원격 장애를 오래 기다리지 않게 한다.
            return new Request.Options(250, TimeUnit.MILLISECONDS, 750, TimeUnit.MILLISECONDS, false);
        }

        @Bean
        public Retryer reorderExplanationListRetryer() {
            return Retryer.NEVER_RETRY;
        }

        @Bean
        public Logger.Level reorderExplanationListLoggerLevel() {
            return Logger.Level.NONE;
        }
    }
}
