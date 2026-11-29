package com.commercefoundry.domainlayer.conversation.adapter.out.redis;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationStreamTicketPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import java.time.Duration;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 1회용 WebSocket 티켓 (#470 PR-1a). 키 {@code support:ws-ticket:<티켓>}, 값은 연결 권한(대화 · 주체 아이디, 연락처 없음), TTL 이 수명이다.
 * 꺼내기는 {@code GETDEL} 한 명령이라 같은 티켓으로 두 번 붙을 수 없다.
 */
@Component
@RequiredArgsConstructor
public class ConversationStreamTicketRedisAdapter implements ConversationStreamTicketPort {

    static final String KEY_PREFIX = "support:ws-ticket:";

    private final StringRedisTemplate redis;

    @Override
    public void save(String ticket, ConversationStreamGrant grant, Duration ttl) {
        redis.opsForValue().set(KEY_PREFIX + ticket, grant.encode(), ttl);
    }

    @Override
    public Optional<ConversationStreamGrant> consume(String ticket) {
        String value = redis.opsForValue().getAndDelete(KEY_PREFIX + ticket);
        if (value == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(ConversationStreamGrant.decode(value));
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
    }
}
