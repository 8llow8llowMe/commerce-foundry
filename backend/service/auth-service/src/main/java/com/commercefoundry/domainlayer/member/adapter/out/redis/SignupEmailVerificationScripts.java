package com.commercefoundry.domainlayer.member.adapter.out.redis;

import org.springframework.data.redis.core.script.RedisScript;

final class SignupEmailVerificationScripts {

    static final long ALLOWED = -1;
    static final long INVALID = -2;
    static final long CODE_COLLISION = -3;

    // 가입 인증 전용 키만 사용한다. 여러 키를 함께 갱신하는 스크립트는 기존 auth Redis와 같이 standalone을 전제로 한다.
    static final RedisScript<Long> RESERVE = RedisScript.of("""
        local ttl = redis.call('PTTL', KEYS[2])
        if ttl == -1 then
          return redis.error_reply('signup email cooldown missing expiry')
        end
        if ttl >= 0 then
          return ttl
        end
        local time = redis.call('TIME')
        local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
        redis.call('ZREMRANGEBYSCORE', KEYS[3], '-inf', now)
        if redis.call('ZSCORE', KEYS[3], ARGV[2]) then
          return -3
        end
        redis.call('ZADD', KEYS[3], now + tonumber(ARGV[3]), ARGV[2])
        redis.call('PEXPIRE', KEYS[3], ARGV[3])
        redis.call('HSET', KEYS[1], 'issuance', ARGV[1], 'digest', ARGV[2], 'state', 'pending', 'failures', '0')
        redis.call('PEXPIRE', KEYS[1], ARGV[3])
        redis.call('SET', KEYS[2], '1', 'PX', ARGV[4])
        return -1
        """, Long.class);

    // 늦게 끝난 발송은 같은 발급 건일 때만 코드 상태를 바꾼다. 원래 만료 시각을 보존한다.
    static final RedisScript<Long> ACTIVATE = RedisScript.of("""
        if redis.call('HGET', KEYS[1], 'issuance') == ARGV[1]
          and redis.call('HGET', KEYS[1], 'state') == 'pending' then
          return redis.call('HSET', KEYS[1], 'state', 'active')
        end
        return 0
        """, Long.class);

    // 코드 검증·소비와 증표 발급 사이에 다른 요청이 끼어들 수 없다. 증표의 만료는 코드와 독립적이다.
    static final RedisScript<Long> VERIFY = RedisScript.of("""
        local ttl = redis.call('PTTL', KEYS[1])
        if ttl < 0 or redis.call('HGET', KEYS[1], 'state') ~= 'active' then
          return -2
        end
        if tonumber(redis.call('HGET', KEYS[1], 'failures')) >= tonumber(ARGV[4]) then
          return ttl
        end
        if redis.call('HGET', KEYS[1], 'digest') ~= ARGV[1] then
          redis.call('HINCRBY', KEYS[1], 'failures', 1)
          return -2
        end
        redis.call('HSET', KEYS[1], 'state', 'used')
        redis.call('SET', KEYS[2], ARGV[2], 'PX', ARGV[3])
        return -1
        """, Long.class);

    static final RedisScript<Long> CONSUME = RedisScript.of("""
        if redis.call('PTTL', KEYS[1]) < 0 or redis.call('GET', KEYS[1]) ~= ARGV[1] then
          return 0
        end
        return redis.call('DEL', KEYS[1])
        """, Long.class);

    private SignupEmailVerificationScripts() {
    }
}
