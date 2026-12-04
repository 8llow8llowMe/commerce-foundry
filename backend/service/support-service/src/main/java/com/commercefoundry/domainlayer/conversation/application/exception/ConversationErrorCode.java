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
    // AI 메시지 피드백(#472) — 같은 메시지 · 같은 운영자 행이 이미 있음(동시 삽입의 패자 포함). SUPPORT_013 과 달리 낙관 재시도 대상이 아니다.
    // SUPPORT_030 은 피드백 대상 메시지 404 용으로 비워 둔다
    CS_MESSAGE_FEEDBACK_CONFLICT("SUPPORT_031", "Feedback for this message already exists.", HttpStatus.CONFLICT),
    ASSIGNMENT_AUTH_UNAVAILABLE("SUPPORT_503", "운영자 배정 자격을 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    INVALID_REQUEST("SUPPORT_100", "Invalid request.", HttpStatus.BAD_REQUEST),
    INVALID_OWNER("SUPPORT_110", "Conversation owner must be a positive identifier.", HttpStatus.BAD_REQUEST),
    INVALID_LOCALE("SUPPORT_111", "Conversation locale is required.", HttpStatus.BAD_REQUEST),
    INVALID_MESSAGE_KEY("SUPPORT_112", "Message key must be a canonical lowercase UUID.", HttpStatus.BAD_REQUEST),
    INVALID_MESSAGE_CONTENT("SUPPORT_113", "Message content must contain 1 to 2000 UTF-16 units.", HttpStatus.BAD_REQUEST),
    INVALID_MESSAGE_CURSOR("SUPPORT_114", "Message cursor must be between zero and the observed last sequence.", HttpStatus.BAD_REQUEST),
    INVALID_MESSAGE_PAGE_SIZE("SUPPORT_115", "Message page size must be between 1 and 100.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
