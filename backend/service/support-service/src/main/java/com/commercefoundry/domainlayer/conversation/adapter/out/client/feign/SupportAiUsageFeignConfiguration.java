package com.commercefoundry.domainlayer.conversation.adapter.out.client.feign;

import feign.Logger;
import feign.Request;
import feign.Retryer;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Bean;

/** 원장 클라이언트 컨텍스트 전용. 응답을 잃은 예약은 중복 전송할 수 없고 서비스 토큰은 로그·리다이렉트로 넘기지 않는다. */
public class SupportAiUsageFeignConfiguration {

    @Bean
    public Request.Options supportAiUsageOptions() {
        return new Request.Options(2, TimeUnit.SECONDS, 3, TimeUnit.SECONDS, false);
    }

    @Bean
    public Retryer supportAiUsageRetryer() {
        return Retryer.NEVER_RETRY;
    }

    @Bean
    public Logger.Level supportAiUsageLoggerLevel() {
        return Logger.Level.NONE;
    }
}
