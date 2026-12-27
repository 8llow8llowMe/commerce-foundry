package com.commercefoundry.domainlayer.withdrawal.application.exception;

/**
 * 회원 탈퇴 요청 검증 메시지 — {@code "AUTH_1xx:사용자 메시지"} ({@code coding-conventions.md} §8-2). DTO 는 이 상수만 참조한다.
 * 105 는 가입 · 재설정의 비밀번호 길이와 같은 뜻이라 같은 코드 · 같은 문구다. 새 번호를 만들지 않는다.
 */
public final class WithdrawalValidationMessage {

    public static final String CURRENT_PASSWORD_LENGTH_INVALID = "AUTH_105:비밀번호는 8자 이상 64자 이하여야 합니다.";

    private WithdrawalValidationMessage() {
    }
}
