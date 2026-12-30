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

    // AI 메시지 피드백 어드민 API(#472). 123 · 124 는 상담 지표가 쓴다. 127(기간) · 129(커서)는 파싱 뒤 판정이라 ConversationErrorCode 로만 낸다
    public static final String FEEDBACK_REASON = "SUPPORT_125:피드백 사유는 WRONG_ANSWER, NO_EVIDENCE, POLICY_VIOLATION 중 하나를 골라야 합니다.";
    public static final String FEEDBACK_MEMO = "SUPPORT_126:메모는 1000자 이하로, 개인정보를 가린 뒤 500자 이하여야 합니다.";
    public static final String FEEDBACK_PAGE_SIZE = "SUPPORT_128:페이지 크기는 1부터 100입니다.";

    // 장기 미수락 관측 internal API(#471). 누락 · 형식 오류도 같은 필드 코드다
    public static final String HANDOFF_OBSERVATION_MIN_WAIT = "SUPPORT_130:최소 대기 시간(분)은 1부터 1440입니다.";
    public static final String HANDOFF_OBSERVATION_SIZE = "SUPPORT_131:조회 크기는 1부터 100입니다.";
    // 커서 쌍 누락 · 시각 형식 · 아이디 형식이 모두 같은 코드다
    public static final String HANDOFF_OBSERVATION_CURSOR =
        "SUPPORT_132:다음 페이지 커서는 afterHandoffRequestedAt(ISO-8601 시각)과 afterConversationId(양의 정수 문자열)를 함께 보내야 합니다.";

    // 고객 해결 확인 API(#1783)
    public static final String ANSWER_MESSAGE_ID = "SUPPORT_133:확인할 답변 아이디는 양의 정수 문자열이어야 합니다.";

    // 대화별 보존 보류 어드민 API(#470)
    public static final String RETENTION_HOLD_REASON =
        "SUPPORT_135:보류 사유는 CUSTOMER_DISPUTE, PAYMENT_DISPUTE, LEGAL_REQUEST, INCIDENT_INVESTIGATION 중 하나를 골라야 합니다.";
    public static final String RETENTION_HOLD_RELEASE_REASON = "SUPPORT_136:해제 사유는 REASON_ENDED, PLACED_BY_MISTAKE 중 하나를 골라야 합니다.";
    public static final String RETENTION_HOLD_ID = "SUPPORT_137:보류 아이디는 양수입니다.";

    private ConversationValidationMessage() {
    }
}
