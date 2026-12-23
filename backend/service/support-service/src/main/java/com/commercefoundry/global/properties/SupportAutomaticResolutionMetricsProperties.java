package com.commercefoundry.global.properties;

import java.time.LocalDate;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.format.annotation.DateTimeFormat;

/**
 * 어드민 일별 지표의 AI 자동 해결률 조회 시점 관측 (#1783, support-conversation-guide.md "재문의 기간과 자동 해결률 결정"). 비밀값이 아니다.
 *
 * @param evidenceFrom 고객 해결 확인 화면이 하루 종일 배포돼 있던 첫 서울 날짜(yyyy-MM-dd). 비어 있으면 관측하지 않는다(기본). 이 날짜 전은 확인을 남길 수
 *     없었으므로 0%가 아니라 미산출이다. FE 파서가 {@code automaticResolutionRate} 의 값을 받게 된 뒤에 넣는다. 관측 창 N 은
 *     {@link SupportRecontactMetricsProperties#observationDays()} 를 같이 쓴다
 */
@ConfigurationProperties(prefix = "support.metrics.automatic-resolution")
public record SupportAutomaticResolutionMetricsProperties(
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate evidenceFrom
) {
}
