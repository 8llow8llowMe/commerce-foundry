package com.commercefoundry.redis.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

@ExtendWith(OutputCaptureExtension.class)
class RedisWriteProbeTest {

    @Test
    @SuppressWarnings("unchecked")
    void signalsSustainedFailureOnceAndReportsRecoveryWithoutLoggingDetails(CapturedOutput output) {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        doThrow(new DataAccessResourceFailureException("test-only-sensitive-detail"))
            .doThrow(new DataAccessResourceFailureException("test-only-sensitive-detail"))
            .doThrow(new DataAccessResourceFailureException("test-only-sensitive-detail"))
            .doNothing()
            .when(values).set(anyString(), eq("1"), eq(Duration.ofMinutes(2)));

        RedisWriteProbe probe = new RedisWriteProbe(redis, "auth");
        probe.check();
        assertThat(output.getAll()).doesNotContain("REDIS_WRITE_PROBE_DOWN");
        probe.check();
        probe.check();
        probe.check();

        assertThat(output.getAll()).containsOnlyOnce("REDIS_WRITE_PROBE_DOWN")
            .containsOnlyOnce("REDIS_WRITE_PROBE_RECOVERED")
            .doesNotContain("test-only-sensitive-detail");
    }
}
