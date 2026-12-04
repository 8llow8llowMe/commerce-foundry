package com.commercefoundry.domainlayer.product.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.support.StockReorderStringDeserializer;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import feign.Logger;
import feign.Request;
import feign.Retryer;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import tools.jackson.databind.annotation.JsonDeserialize;

@FeignClient(name = "${feign-client.target-services.operations-service:operations-service}", contextId = "stockReorderExplanationJobClient",
    configuration = {InternalFeignClientConfiguration.class, StockReorderExplanationJobClient.Settings.class})
public interface StockReorderExplanationJobClient {

    @PostMapping("/internal/v1/reorder-explanations")
    ResponseEntity<Response<Receipt>> register(@RequestBody Registration request);

    record Registration(long skuId, Instant calculatedAt, long requestedByMemberId) {
    }

    record Receipt(@JsonDeserialize(using = StockReorderStringDeserializer.class) String jobId) {
    }

    // 대상 전용 설정. 리다이렉트, 자동 재시도, 토큰 및 본문 로그를 허용하지 않는다.
    final class Settings {

        @Bean
        public Request.Options reorderExplanationOptions() {
            return new Request.Options(2, TimeUnit.SECONDS, 6, TimeUnit.SECONDS, false);
        }

        @Bean
        public Retryer reorderExplanationRetryer() {
            return Retryer.NEVER_RETRY;
        }

        @Bean
        public Logger.Level reorderExplanationLoggerLevel() {
            return Logger.Level.NONE;
        }
    }
}
