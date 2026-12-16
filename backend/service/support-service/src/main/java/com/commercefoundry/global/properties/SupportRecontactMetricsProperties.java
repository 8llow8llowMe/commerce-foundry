package com.commercefoundry.global.properties;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 어드민 일별 지표의 재문의율 조회 시점 관측 (#472, support-conversation-guide.md "상담 품질 지표"). 비밀값이 아니다.
 *
 * @param enabled 켜면 날짜 행의 {@code recontact} 를 관측하고 {@code recontactRate} 를 채운다. 기본 꺼짐 — FE 파서가 {@code recontactRate} 의 값을 받게 된 뒤에 켠다
 * @param observationDays 재문의 관측 창 N(일, N × 24시간). 기본 7 — 업계 FCR · 재문의 관측의 흔한 창이고 비회원 세션 수명(발급 후 7일 고정)을 넘지 않는다.
 *     1~30 밖이면 기동하지 않는다
 */
@Validated
@ConfigurationProperties(prefix = "support.metrics.recontact")
public record SupportRecontactMetricsProperties(
    @DefaultValue("false") boolean enabled,
    @Min(1) @Max(30) @DefaultValue("7") int observationDays
) {
}
