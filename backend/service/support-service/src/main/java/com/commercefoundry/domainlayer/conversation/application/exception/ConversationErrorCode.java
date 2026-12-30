package com.commercefoundry.domainlayer.conversation.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ConversationErrorCode {
    NOT_FOUND("SUPPORT_010", "Conversation is unavailable.", HttpStatus.NOT_FOUND),
    MESSAGE_STATE_UNAVAILABLE("SUPPORT_011", "Conversation does not accept new messages.", HttpStatus.CONFLICT),
    LOCK_UNAVAILABLE("SUPPORT_012", "Conversation is busy. Retry later.", HttpStatus.CONFLICT),
    CONCURRENTLY_CHANGED("SUPPORT_013", "Conversation was concurrently changed.", HttpStatus.CONFLICT),
    MESSAGE_CONFLICT("SUPPORT_014", "Message request conflicts with an existing message.", HttpStatus.CONFLICT),
    SEQUENCE_EXHAUSTED("SUPPORT_015", "Conversation sequence is exhausted.", HttpStatus.CONFLICT),
    // 소유자당 열린 대화 1개(#470 B2b-2) — 동시에 만들려던 요청의 패자. 다시 요청하면 이미 열린 대화를 받는다
    OPEN_CONVERSATION_CONFLICT("SUPPORT_016", "An open conversation was created concurrently. Retry to receive it.", HttpStatus.CONFLICT),
    TRANSITION_NOT_ALLOWED("SUPPORT_020", "Conversation cannot change to the requested state.", HttpStatus.CONFLICT),
    // 어드민 수락 전용 — 운영자 화면에 그대로 보일 수 있어 업무 언어로 쓴다
    ALREADY_TAKEN("SUPPORT_021", "다른 상담원이 이미 맡았거나 상담원 대기 중인 대화가 아닙니다.", HttpStatus.CONFLICT),
    GUEST_HANDOFF_DISABLED("SUPPORT_022", "Agent handoff is unavailable for guest conversations.", HttpStatus.CONFLICT),
    // 어드민 상담원 메시지 전용 — 업무 언어
    NOT_ASSIGNEE("SUPPORT_023", "내가 맡아 상담 중인 대화에만 답할 수 있습니다.", HttpStatus.CONFLICT),
    ASSIGNEE_INELIGIBLE("SUPPORT_024", "상담을 배정할 수 있는 운영자가 아닙니다.", HttpStatus.BAD_REQUEST),
    RESOLUTION_ANSWER_MISMATCH("SUPPORT_025", "Only the latest public AI answer can be confirmed as resolved.", HttpStatus.CONFLICT),
    // AI 메시지 피드백(#472) — 대상이 그 대화의 AI 메시지가 아님. 대화 없음 · 메시지 없음 · AI 가 아님 · 다른 대화를 구분하지 않는다(어드민 화면 문구라 업무 언어)
    CS_MESSAGE_FEEDBACK_TARGET_NOT_FOUND("SUPPORT_030", "피드백할 AI 답변을 이 대화에서 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    // AI 메시지 피드백(#472) — 같은 메시지 · 같은 운영자 행이 이미 있고 사유 · 메모가 다름(동시 삽입의 패자 포함). SUPPORT_013 과 달리 낙관 재시도 대상이 아니다.
    CS_MESSAGE_FEEDBACK_CONFLICT("SUPPORT_031", "이 답변에 다른 사유나 메모로 남긴 피드백이 이미 있습니다.", HttpStatus.CONFLICT),
    // 대화별 보존 보류(#470) — 어드민 화면 문구라 업무 언어
    RETENTION_HOLD_CONFLICT("SUPPORT_032", "이 대화의 보류가 이미 다른 사유로 걸려 있거나 풀렸습니다. 다시 조회해 주세요.", HttpStatus.CONFLICT),
    RETENTION_HOLD_NOT_FOUND("SUPPORT_033", "이 대화에서 해당 보류를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    ASSIGNMENT_AUTH_UNAVAILABLE("SUPPORT_503", "운영자 배정 자격을 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    INVALID_REQUEST("SUPPORT_100", "Invalid request.", HttpStatus.BAD_REQUEST),
    INVALID_OWNER("SUPPORT_110", "Conversation owner must be a positive identifier.", HttpStatus.BAD_REQUEST),
    INVALID_LOCALE("SUPPORT_111", "Conversation locale is required.", HttpStatus.BAD_REQUEST),
    INVALID_MESSAGE_KEY("SUPPORT_112", "Message key must be a canonical lowercase UUID.", HttpStatus.BAD_REQUEST),
    INVALID_MESSAGE_CONTENT("SUPPORT_113", "Message content must contain 1 to 2000 UTF-16 units.", HttpStatus.BAD_REQUEST),
    INVALID_MESSAGE_CURSOR("SUPPORT_114", "Message cursor must be between zero and the observed last sequence.", HttpStatus.BAD_REQUEST),
    INVALID_MESSAGE_PAGE_SIZE("SUPPORT_115", "Message page size must be between 1 and 100.", HttpStatus.BAD_REQUEST),
    // AI 메시지 피드백 어드민 API(#472) — 필드별 검증 코드. 125(사유) · 126(메모) · 128(크기)은 ConversationValidationMessage 와 같은 번호다
    INVALID_FEEDBACK_MEMO("SUPPORT_126", "메모는 1000자 이하로, 개인정보를 가린 뒤 500자 이하여야 합니다.", HttpStatus.BAD_REQUEST),
    INVALID_FEEDBACK_PERIOD("SUPPORT_127", "조회 날짜는 yyyy-MM-dd 이고, 기간은 1일부터 92일까지입니다.", HttpStatus.BAD_REQUEST),
    INVALID_FEEDBACK_PAGE_SIZE("SUPPORT_128", "페이지 크기는 1부터 100입니다.", HttpStatus.BAD_REQUEST),
    INVALID_FEEDBACK_CURSOR("SUPPORT_129", "다음 페이지 커서가 올바르지 않습니다. 같은 기간으로 처음부터 다시 조회해 주세요.", HttpStatus.BAD_REQUEST),
    // 장기 미수락 관측 internal API(#471) — 파라미터 누락 · 형식 오류의 필드 코드. 범위 오류는 ConversationValidationMessage 의 같은 번호다
    INVALID_HANDOFF_OBSERVATION_MIN_WAIT("SUPPORT_130", "최소 대기 시간(분)은 1부터 1440입니다.", HttpStatus.BAD_REQUEST),
    INVALID_HANDOFF_OBSERVATION_SIZE("SUPPORT_131", "조회 크기는 1부터 100입니다.", HttpStatus.BAD_REQUEST),
    // 커서 쌍은 바인딩이 실패하지 않는 문자열이라 ConversationValidationMessage 의 같은 번호로만 나간다 — 코드 목록을 맞추려 둔다
    INVALID_HANDOFF_OBSERVATION_CURSOR("SUPPORT_132",
        "다음 페이지 커서는 afterHandoffRequestedAt(ISO-8601 시각)과 afterConversationId(양의 정수 문자열)를 함께 보내야 합니다.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
