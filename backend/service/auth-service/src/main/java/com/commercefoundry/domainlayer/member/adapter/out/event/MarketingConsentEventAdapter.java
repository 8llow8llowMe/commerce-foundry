package com.commercefoundry.domainlayer.member.adapter.out.event;

import com.commercefoundry.domainlayer.member.application.port.out.MarketingConsentEventPort;
import com.commercefoundry.domainlayer.member.domain.model.AgreementType;
import com.commercefoundry.domainlayer.member.domain.model.MarketingConsentSource;
import com.commercefoundry.domainlayer.member.domain.model.MemberAgreement;
import com.commercefoundry.messaging.publish.DomainEvent;
import com.commercefoundry.messaging.publish.EventPublisher;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 광고성 정보 수신 동의 · 거부 · 철회를 messaging-core {@link EventPublisher} 로 outbox({@code auth.outbox})에 넣는다 (#230 C3a).
 * 메시징이 꺼져 있어도 저장은 하고 릴레이만 멈춘다. 토픽은 {@code <namespace>.auth.marketing-consent-changed}, 키는 회원 아이디다 — 같은 회원의 처리가 한 파티션에서
 * 순서대로 간다(마케팅 철회 뒤 야간 철회 순서가 유지된다).
 */
@Component
@RequiredArgsConstructor
public class MarketingConsentEventAdapter implements MarketingConsentEventPort {

    private final EventPublisher eventPublisher;
    private final Clock clock;

    @Override
    public void changed(List<MemberAgreement> rows, MarketingConsentSource source) {
        Instant processedAt = clock.instant();
        for (MemberAgreement row : rows) {
            if (row.agreementType() != AgreementType.MARKETING && row.agreementType() != AgreementType.MARKETING_NIGHT) {
                continue;
            }
            String memberId = Long.toString(row.memberId());
            MarketingConsentChangedMessage message = new MarketingConsentChangedMessage(memberId, Long.toString(row.id()), row.agreementType().name(),
                row.agreed(), row.termsVersion(), source.name(), processedAt);
            eventPublisher.publish(new DomainEvent(MarketingConsentChangedMessage.AGGREGATE_TYPE, memberId, MarketingConsentChangedMessage.EVENT_TYPE,
                MarketingConsentChangedMessage.SCHEMA_VERSION, message));
        }
    }
}
