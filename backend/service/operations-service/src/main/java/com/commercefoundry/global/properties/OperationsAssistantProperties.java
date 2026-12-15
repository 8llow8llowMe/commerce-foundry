package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 운영 비서 설정 (#224, {@code operations-assistant.md}). <b>기본 OFF</b> — 꺼져 있으면 어드민 질문 접수({@code POST /api/v1/admin/assistant/questions})는
 * 권한 확인 뒤 작업을 만들지 않고 503 {@code OPERATIONS_ASSISTANT_502} 로 답한다. 이미 저장된 질문의 조회는 이 플래그와 무관하다.
 *
 * @param questionSubmissionEnabled 어드민 질문 접수 여부. 같은 Kafka 그룹에서 실행 신호를 받는 모든 워커가 질문 처리기를 등록한 것을 확인한 뒤 켠다
 */
@ConfigurationProperties("operations.assistant")
public record OperationsAssistantProperties(@DefaultValue("false") boolean questionSubmissionEnabled) {
}
