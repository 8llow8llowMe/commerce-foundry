package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.SupportRetentionProperties;
import com.commercefoundry.messaging.properties.MessagingProperties;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** 상담 본문 보존 정리(#470)의 실행 조건. 꺼져 있으면(기본) 설정 · 락 · 스레드가 모두 없다. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("support.retention.enabled")
@EnableConfigurationProperties(SupportRetentionProperties.class)
public class SupportRetentionConfig {

    /** 몇 분씩 걸릴 수 있어 다른 정기 작업 · WebSocket 과 스레드를 나눈다. 타입으로 주입받는 곳이 이 빈을 고르지 않게 후보에서 뺀다. */
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler supportRetentionTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("support-retention-");
        return scheduler;
    }

    /** outbox 릴레이와 같은 ShedLock 테이블을 다른 이름의 행으로 쓴다 — 새 DDL 이 없다. */
    @Bean
    SupportRetentionLock supportRetentionLock(DataSource dataSource, MessagingProperties messagingProperties, Clock clock) {
        return new SupportRetentionLock(dataSource, messagingProperties.outbox().relay().lockTable(), clock);
    }
}
