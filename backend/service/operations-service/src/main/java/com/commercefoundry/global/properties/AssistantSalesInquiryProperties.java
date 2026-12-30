package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 운영 비서 매출 문장 문의 설정 (#224, {@code operations-assistant.md} "매출 문장 문의"). <b>기본 OFF</b> — 꺼져 있으면
 * {@code POST /api/v1/admin/assistant/sales-inquiries} 는 권한 확인 뒤 작업을 만들지 않고 503 {@code OPERATIONS_ASSISTANT_502} 로 답하고,
 * 이미 대기 중인 작업은 모델을 부르지 않고 실패로 끝난다. 저장된 문의의 조회는 이 플래그와 무관하다.
 *
 * @param enabled 문의 접수와 실행 여부. 같은 Kafka 그룹의 모든 작업자가 처리기와 {@code assistant-openai} 프로필을 갖춘 뒤 켠다
 */
@ConfigurationProperties("operations.assistant.sales-inquiry")
public record AssistantSalesInquiryProperties(@DefaultValue("false") boolean enabled) {
}
