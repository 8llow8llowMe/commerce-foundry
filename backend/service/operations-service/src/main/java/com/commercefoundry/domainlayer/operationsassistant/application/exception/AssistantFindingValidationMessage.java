package com.commercefoundry.domainlayer.operationsassistant.application.exception;

/**
 * 어드민 탐지 결과 조회 요청 검증 메시지 — {@code "<코드>:<문구>"} ({@code coding-conventions.md} §8-2). 대역은 {@code ASSISTANT_FINDING_1xx} 다.
 */
public final class AssistantFindingValidationMessage {

    public static final String PAGE_MIN = "ASSISTANT_FINDING_101:page 는 0 이상이어야 합니다.";
    public static final String SIZE_RANGE = "ASSISTANT_FINDING_102:size 는 1 이상 100 이하여야 합니다.";
    public static final String TYPE_PATTERN = "ASSISTANT_FINDING_103:type 은 영문 대문자로 시작하는 영문 대문자 · 숫자 · 밑줄 1 ~ 48자여야 합니다.";

    private AssistantFindingValidationMessage() {
    }
}
