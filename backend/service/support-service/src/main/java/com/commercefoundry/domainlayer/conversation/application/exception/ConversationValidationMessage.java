package com.commercefoundry.domainlayer.conversation.application.exception;

/**
 * 상담 대화 어드민 API 의 요청 검증 메시지. 110~115 는 지식 검증 메시지와 대화 오류가 이미 함께 쓰므로 116 부터 쓴다(#471).
 */
public final class ConversationValidationMessage {

    public static final String CONVERSATION_ID = "SUPPORT_116:대화 아이디는 양수입니다.";
    public static final String PAGE = "SUPPORT_117:페이지는 0 이상입니다.";
    public static final String SIZE = "SUPPORT_118:페이지 크기는 1부터 100입니다.";
    public static final String TARGET_STATUS = "SUPPORT_119:바꿀 상태는 해결(RESOLVED) 또는 종료(CLOSED)만 고를 수 있습니다.";
    public static final String ASSIGNEE = "SUPPORT_120:담당자 조건은 ME 만 쓸 수 있습니다.";

    public static final String ASSIGNEE_MEMBER_ID = "SUPPORT_121:담당 운영자 아이디는 양의 정수 문자열이어야 합니다.";
    public static final String WAIT_RANGE = "SUPPORT_122:상담원 대기 상태에서 기준 시각과 올바른 대기 시간 범위를 입력해 주세요.";

    private ConversationValidationMessage() {
    }
}
