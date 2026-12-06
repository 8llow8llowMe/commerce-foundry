package com.commercefoundry.domainlayer.campaign.application.port.out;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;

/**
 * 마케팅 메시지 발송 채널 (#230). C1 은 스텁 어댑터 하나뿐이다 — 아무것도 보내지 않는다. 이메일 · 알림톡 제공사 연동은 C3 이다
 * (키는 Vault 에 두고 저장소에는 이름만, {@code secret-management.md}).
 *
 * <p>C3 의 실제 어댑터는 발송 예약 아이디를 제공사 멱등 키로 넘긴다 — 상태 기록 전에 실패해 다시 실행돼도 같은 고객에게 두 번 나가지 않게.
 * 연락처는 이 어댑터가 발송 직전에 읽고 저장 · 로그에 남기지 않는다.
 */
public interface MarketingMessageSenderPort {

    /** 채널 응답 분류를 반환한다. 스텁은 STUB_ACCEPTED를 반환한다. */
    MarketingChannelResult send(MarketingDelivery delivery);
}
