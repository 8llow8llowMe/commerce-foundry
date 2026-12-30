package com.commercefoundry.global.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * JPA Auditing 은 {@code BaseEntity} 의 생성·수정 시각을 채운다. 스케줄링은 늘 켜 두고, 돌릴 작업이 있는지는 작업마다 자기 스위치가 정한다 —
 * 상담 본문 보존 정리(#470)는 {@code support.retention.enabled} 가 켜질 때만 스케줄러 빈이 생긴다({@link SupportRetentionConfig}).
 */
@Configuration
@EnableJpaAuditing
@EnableScheduling
public class SupportServiceFeaturesConfig {

}
