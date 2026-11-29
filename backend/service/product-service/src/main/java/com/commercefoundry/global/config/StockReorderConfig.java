package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.StockReorderProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 재주문 추천 재계산(#229 ②) 전용 1스레드 스케줄러. 기본 스케줄러(스레드 1개)를 쓰면 집계 동안 선점 만료 스윕이 밀리므로 나눈다.
 * {@code defaultCandidate = false} 라 다른 {@code @Scheduled} 의 기본 스케줄러가 되지 않는다. 게이트가 꺼져 있으면 스레드를 만들지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StockReorderProperties.class)
public class StockReorderConfig {

    @Bean(defaultCandidate = false)
    @ConditionalOnBooleanProperty(StockReorderProperties.ENABLED)
    public ThreadPoolTaskScheduler stockReorderTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("stock-reorder-");
        // 버려진 재계산은 쓰기 트랜잭션 전이면 아무것도 남기지 않고, 다음 기동에서 처음부터 다시 계산한다.
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setAwaitTerminationSeconds(15);
        return scheduler;
    }
}
