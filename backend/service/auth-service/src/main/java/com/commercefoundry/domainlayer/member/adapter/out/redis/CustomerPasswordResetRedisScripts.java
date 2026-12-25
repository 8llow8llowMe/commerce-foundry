package com.commercefoundry.domainlayer.member.adapter.out.redis;

import org.springframework.data.redis.core.script.RedisScript;

/**
 * 고객 비밀번호 재설정 요청 한도의 Lua 스크립트 (#1879). 여러 한도의 확인과 더하기, TTL 을 한 스크립트에서 한다 ({@code coding-conventions.md} §9-7).
 * standalone 전용이다 — Redis Cluster 로 바꾸면 KEYS 가 같은 슬롯에 있어야 한다({@link RefreshTokenRedisScripts} 와 같다).
 */
final class CustomerPasswordResetRedisScripts {

    /**
     * KEYS[i] 시도 키, ARGV[2i-1] 한도, ARGV[2i] 창(ms). 통과하면 {@code -1}, 막히면 다시 허용될 때까지 남은 시간(ms)이다.
     *
     * <ul>
     *   <li>먼저 모든 키를 읽는다. 하나라도 한도에 닿았으면 아무 키도 바꾸지 않는다. 여럿이면 가장 긴 남은 시간을 돌려준다</li>
     *   <li>모두 남았으면 모든 키를 INCR 한다. PEXPIRE 는 TTL 이 없을 때만 건다 — 이어지는 시도는 창을 늘리지 않는다</li>
     *   <li>한도에 닿은 키에 TTL 이 없으면 창을 다시 건다 — 영구 키가 남아 영영 막히지 않게</li>
     * </ul>
     * 값이 정수 문자열이 아니면 더하기 전에 스크립트 오류로 끝낸다 — 어댑터가 저장소 장애(503)로 바꾼다.
     */
    static final RedisScript<Long> ADMIT = RedisScript.of("""
        local wait = -1
        for i, key in ipairs(KEYS) do
          local raw = redis.call('GET', key)
          if raw then
            if not string.match(raw, '^%d+$') then
              return redis.error_reply('invalid password reset attempt count')
            end
            if tonumber(raw) >= tonumber(ARGV[i * 2 - 1]) then
              local ttl = redis.call('PTTL', key)
              if ttl < 0 then
                redis.call('PEXPIRE', key, ARGV[i * 2])
                ttl = tonumber(ARGV[i * 2])
              end
              if ttl > wait then
                wait = ttl
              end
            end
          end
        end
        if wait >= 0 then
          return wait
        end
        for i, key in ipairs(KEYS) do
          redis.call('INCR', key)
          if redis.call('PTTL', key) < 0 then
            redis.call('PEXPIRE', key, ARGV[i * 2])
          end
        end
        return -1
        """, Long.class);

    /** KEYS[1] 시도 키. 1회를 되돌린다. 마지막 1회면 키를 지우고, 없으면 아무 일도 없다 — 음수 · TTL 없는 키를 만들지 않는다. DECR 은 TTL 을 바꾸지 않는다. */
    static final RedisScript<Long> RELEASE = RedisScript.of("""
        local count = tonumber(redis.call('GET', KEYS[1]) or '0')
        if not count or count <= 1 then
          redis.call('DEL', KEYS[1])
          return 0
        end
        return redis.call('DECR', KEYS[1])
        """, Long.class);

    private CustomerPasswordResetRedisScripts() {
    }
}
