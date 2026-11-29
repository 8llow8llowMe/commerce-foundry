package com.commercefoundry.domainlayer.campaign.domain.model;

/**
 * 마케팅 발송 예약 상태 (#230 PR-C1). 전이는 {@link MarketingDelivery} 의 메서드로만 한다 — 예약({@code SCHEDULED})에서 끝 상태 하나로 한 번만 간다.
 *
 * <p><b>실제 발송 상태는 아직 없다</b> — 발송 채널(이메일 · 알림톡) 연동은 C3 이다. 그때까지 끝 상태는 스텁이 받았다는 {@code STUB_ACCEPTED} 이고,
 * 고객에게 아무것도 나가지 않았다. 운영 화면 · 지표에서 실제 발송으로 세지 않는다.
 */
public enum MarketingDeliveryStatus {
    /** 예약됨 — 예약 시각에 실행한다 */
    SCHEDULED,
    /** 스텁 발송 채널이 받았다 — 실제로는 보내지 않았다(C3 전) */
    STUB_ACCEPTED,
    /** 실행 직전 다시 확인했더니 수신 동의가 없다(철회 · 탈퇴 등) — 보내지 않고 멈췄다 */
    SKIPPED_NO_CONSENT;

    public boolean finished() {
        return this != SCHEDULED;
    }
}
