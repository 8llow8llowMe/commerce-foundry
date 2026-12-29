package com.commercefoundry.redis.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@ConditionalOnProperty("commerce.redis.write-probe-owner")
class RedisWriteProbeConfiguration {

    @Bean
    RedisWriteProbe redisWriteProbe(StringRedisTemplate redis, @Value("${commerce.redis.write-probe-owner}") String owner) {
        return new RedisWriteProbe(redis, owner);
    }
}
