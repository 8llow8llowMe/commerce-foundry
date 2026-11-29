package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 환불 기록 연속 실패 경보 (#727, {@code order-flow-guide.md} §5 "환불 기록 연속 실패 경보"). 같은 클레임의 재시도가 503 {@code ORDER_036} 으로
 * {@code threshold} 번 잇달아 실패하면 ERROR 경보 로그를 한 번 남기고, operations 관측 API 가 그 클레임을 센다.
 *
 * @param threshold 연속 실패 기준 — 2~100. 1 은 잠금 경합 같은 일시 실패 한 번에도 경보하므로 받지 않는다
 */
@ConfigurationProperties("order.claim-refund-recording-alert")
public record ClaimRefundRecordingAlertProperties(@DefaultValue("3") int threshold) {

    public ClaimRefundRecordingAlertProperties {
        if (threshold < 2 || threshold > 100) {
            throw new IllegalArgumentException("order.claim-refund-recording-alert.threshold must be 2~100: " + threshold);
        }
    }
}
