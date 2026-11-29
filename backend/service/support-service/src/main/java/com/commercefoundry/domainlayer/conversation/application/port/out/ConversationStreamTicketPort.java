package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import java.time.Duration;
import java.util.Optional;

/** 1회용 WebSocket 티켓 저장 (#470 PR-1a, 설계 3 — Redis {@code GETDEL}). */
public interface ConversationStreamTicketPort {

    void save(String ticket, ConversationStreamGrant grant, Duration ttl);

    /** 한 번만 꺼낸다 — 꺼내면서 지운다. 없거나 만료면 빈 값이다. */
    Optional<ConversationStreamGrant> consume(String ticket);
}
