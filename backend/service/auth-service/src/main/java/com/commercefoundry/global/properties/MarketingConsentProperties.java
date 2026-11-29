package com.commercefoundry.global.properties;

import java.time.Period;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 광고성 정보 수신 동의 (#230 C2).
 *
 * @param reconfirmPeriod 수신 동의 재확인 주기 — 최신 동의가 이보다 오래되면 재확인 대상이다. 기본 2년(정보통신망법 시행령의 수신동의 확인 주기 — 해석은 사용자 결정 항목).
 *     빠지면 기본값, 0 이하면 기동하지 않는다
 */
@ConfigurationProperties(prefix = "auth.marketing-consent")
public record MarketingConsentProperties(Period reconfirmPeriod) {

    public MarketingConsentProperties {
        reconfirmPeriod = reconfirmPeriod == null ? Period.ofYears(2) : reconfirmPeriod;
        if (reconfirmPeriod.isZero() || reconfirmPeriod.isNegative()) {
            throw new IllegalArgumentException("auth.marketing-consent.reconfirm-period 는 0 보다 커야 합니다.");
        }
    }
}
