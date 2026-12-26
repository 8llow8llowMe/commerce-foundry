package com.commercefoundry.domainlayer.member.adapter.out.event;

import com.commercefoundry.domainlayer.member.application.port.out.MemberWithdrawnEventPort;
import com.commercefoundry.messaging.publish.DomainEvent;
import com.commercefoundry.messaging.publish.EventPublisher;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 고객 탈퇴를 messaging-core {@link EventPublisher} 로 outbox({@code auth.outbox})에 넣는다 (#884). 메시징이 꺼져 있어도 저장은 하고 릴레이만 멈춘다.
 * 토픽은 {@code <namespace>.auth.member-withdrawn}, 키는 회원 아이디다.
 */
@Component
@RequiredArgsConstructor
public class MemberWithdrawnEventAdapter implements MemberWithdrawnEventPort {

    private final EventPublisher eventPublisher;

    @Override
    public void withdrawn(long memberId, Instant withdrawnAt) {
        String key = Long.toString(memberId);
        eventPublisher.publish(new DomainEvent(MemberWithdrawnMessage.AGGREGATE_TYPE, key, MemberWithdrawnMessage.EVENT_TYPE,
            MemberWithdrawnMessage.SCHEMA_VERSION, new MemberWithdrawnMessage(key, withdrawnAt)));
    }
}
