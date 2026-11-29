package com.commercefoundry.domainlayer.member.domain.model;

/**
 * 광고성 정보 수신 동의의 현재 상태 (#230 C2) — 마케팅 수신과 야간(기본 21:00~08:00) 수신. 정본은 동의 이력의 유형별 가장 최근 행이다.
 * 야간 수신은 마케팅 수신 동의가 있을 때만 참이다 — 마케팅을 철회하면 야간도 함께 철회된다.
 */
public record MarketingConsent(boolean marketing, boolean night) {

    public MarketingConsent {
        if (night && !marketing) {
            throw new IllegalArgumentException("야간 수신은 마케팅 수신 동의가 있어야 합니다.");
        }
    }

    /** 이력에서 읽은 값 — 마케팅 없이 남은 야간 동의는 동의가 아니다. */
    public static MarketingConsent of(boolean marketing, boolean night) {
        return new MarketingConsent(marketing, marketing && night);
    }

    /**
     * 보낸 값만 바꾼 다음 상태. 마케팅을 철회(false)하면 야간도 false 다.
     *
     * @param marketing null 이면 그대로
     * @param night null 이면 그대로
     * @throws IllegalArgumentException 마케팅 동의 없이 야간 동의(true)를 보냈다 — 요청 검증을 지나온 값이라 여기서 걸리면 호출 코드의 오류다
     */
    public MarketingConsent change(Boolean marketing, Boolean night) {
        boolean nextMarketing = marketing != null ? marketing : this.marketing;
        boolean nextNight = night != null ? night : this.night;
        if (!nextMarketing) {
            if (Boolean.TRUE.equals(night)) {
                throw new IllegalArgumentException("야간 수신은 마케팅 수신 동의가 있어야 합니다.");
            }
            nextNight = false;
        }
        return new MarketingConsent(nextMarketing, nextNight);
    }
}
