package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.StockAlertVelocityThresholdProperties;
import com.commercefoundry.global.properties.StockReorderProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 판매 속도 기준(#229 B안)의 스냅숏 신선도 상한을 재주문 추천 재계산 주기와 함께 기동 시 검증한다.
 * 상한이 재계산 간격 이하이면 정상 운영에서도 주기마다 판매 속도 기준 ↔ 고정 기준이 바뀌어, operations 가 해소 뒤 새 알림을 반복해 낼 수 있다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({StockAlertVelocityThresholdProperties.class, StockReorderProperties.class})
public class StockAlertVelocityThresholdConfig {

    public StockAlertVelocityThresholdConfig(StockAlertVelocityThresholdProperties velocityThreshold, StockReorderProperties reorder) {
        velocityThreshold.requireLongerThan(reorder.fixedDelay());
    }
}
