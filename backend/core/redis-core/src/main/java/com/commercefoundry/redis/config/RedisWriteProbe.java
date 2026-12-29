package com.commercefoundry.redis.config;

import com.commercefoundry.redis.key.RedisKey;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;

final class RedisWriteProbe {

    private static final Logger log = LoggerFactory.getLogger(RedisWriteProbe.class);
    private static final Duration TTL = Duration.ofMinutes(2);
    private static final int FAILURE_THRESHOLD = 2;

    private final StringRedisTemplate redis;
    private final String key;
    private int consecutiveFailures;

    RedisWriteProbe(StringRedisTemplate redis, String owner) {
        this.redis = redis;
        this.key = RedisKey.of(owner, "redis-write-probe", UUID.randomUUID().toString()).value();
    }

    @Scheduled(initialDelay = 30_000, fixedDelay = 30_000)
    void check() {
        try {
            redis.opsForValue().set(key, "1", TTL);
        } catch (DataAccessException e) {
            if (consecutiveFailures < FAILURE_THRESHOLD && ++consecutiveFailures == FAILURE_THRESHOLD) {
                log.warn("REDIS_WRITE_PROBE_DOWN");
            }
            return;
        }
        if (consecutiveFailures == FAILURE_THRESHOLD) {
            log.info("REDIS_WRITE_PROBE_RECOVERED");
        }
        consecutiveFailures = 0;
    }
}
